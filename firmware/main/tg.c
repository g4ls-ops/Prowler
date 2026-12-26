#include "tg.h"

#include <inttypes.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "board.h"
#include "cJSON.h"
#include "cfg.h"
#include "esp_app_desc.h"
#include "esp_crt_bundle.h"
#include "esp_heap_caps.h"
#include "esp_http_client.h"
#include "esp_log.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/task.h"
#include "history.h"
#include "net.h"
#include "sense.h"

static const char *TAG = "tg";
#define POLL_S 25
#define REPLY_MAX 12288
#define MERGE_S 60 /* movements closer than this share one message */

typedef struct { notice_t what; uint32_t a, b, c; } note_t;
typedef struct { esp_http_client_handle_t h; char *buf; int len; bool full; } conn_t;

static QueueHandle_t s_q;
static volatile tg_state_t s_state = TG_OFF;
static volatile uint32_t s_gen; /* changes with the token: both tasks start over */

/* ---------------------------------------------------------------- plumbing */

static esp_err_t on_http(esp_http_client_event_t *e)
{
    conn_t *c = e->user_data;
    if (e->event_id == HTTP_EVENT_ON_DATA && c->buf) {
        if (c->len + e->data_len < REPLY_MAX) {
            memcpy(c->buf + c->len, e->data, (size_t)e->data_len);
            c->len += e->data_len;
            c->buf[c->len] = 0;
        } else {
            c->full = true;
        }
    }
    return ESP_OK;
}

static void hang_up(conn_t *c)
{
    if (c->h) esp_http_client_cleanup(c->h);
    c->h = NULL;
}

/* Calls a Bot API method. Takes the params. Returns the answer (to be freed) or NULL; *code is Telegram's error code, 0 = no connection. */
static cJSON *call(conn_t *c, const char *method, cJSON *params, int timeout_ms, int *code)
{
    int dummy;
    if (code == NULL) code = &dummy;
    *code = 0;
    char *body = params ? cJSON_PrintUnformatted(params) : strdup("{}");
    cJSON_Delete(params);
    if (body == NULL) return NULL;
    char url[176];
    snprintf(url, sizeof(url), "https://api.telegram.org/bot%s/%s", g_cfg.token, method);
    if (c->buf == NULL) c->buf = malloc(REPLY_MAX);
    if (c->buf == NULL) { free(body); return NULL; }
    if (c->h == NULL) {
        esp_http_client_config_t hc = {
            .url = url,
            .event_handler = on_http,
            .user_data = c,
            .crt_bundle_attach = esp_crt_bundle_attach,
            .keep_alive_enable = true,
            .timeout_ms = timeout_ms,
            .buffer_size = 1024,
            .buffer_size_tx = 1024,
        };
        c->h = esp_http_client_init(&hc);
        if (c->h == NULL) { free(body); return NULL; }
    } else {
        esp_http_client_set_url(c->h, url);
        esp_http_client_set_timeout_ms(c->h, timeout_ms);
    }
    c->len = 0;
    c->full = false;
    c->buf[0] = 0;
    esp_http_client_set_method(c->h, HTTP_METHOD_POST);
    esp_http_client_set_header(c->h, "Content-Type", "application/json");
    esp_http_client_set_post_field(c->h, body, (int)strlen(body));
    esp_err_t err = esp_http_client_perform(c->h);
    int status = err == ESP_OK ? esp_http_client_get_status_code(c->h) : 0;
    free(body);
    if (err != ESP_OK) {
        ESP_LOGW(TAG, "%s: %s", method, esp_err_to_name(err)); /* never the address: it holds the token */
        hang_up(c);
        return NULL;
    }
    *code = status;
    cJSON *j = c->full ? NULL : cJSON_ParseWithLength(c->buf, (size_t)c->len);
    if (!cJSON_IsTrue(cJSON_GetObjectItem(j, "ok"))) {
        ESP_LOGW(TAG, "%s: HTTP %d", method, status);
        cJSON_Delete(j);
        return NULL;
    }
    return j;
}

typedef struct { char *s; size_t cap, len; } text_t;
static void put(text_t *t, const char *fmt, ...) __attribute__((format(printf, 2, 3)));
static void put(text_t *t, const char *fmt, ...)
{
    if (t->len >= t->cap) return;
    va_list ap;
    va_start(ap, fmt);
    int n = vsnprintf(t->s + t->len, t->cap - t->len, fmt, ap);
    va_end(ap);
    if (n > 0) t->len += (size_t)n;
    if (t->len > t->cap - 1) t->len = t->cap - 1;
}

/* Keyboards are written as "Label=data|Label=data\nLabel=data" */
static cJSON *keyboard(const char *spec)
{
    cJSON *rows = cJSON_CreateArray(), *row = cJSON_CreateArray();
    char *copy = strdup(spec);
    for (char *p = copy; p && *p;) {
        size_t n = strcspn(p, "|\n");
        char end = p[n];
        p[n] = 0;
        char *eq = strchr(p, '=');
        if (eq) {
            *eq = 0;
            cJSON *b = cJSON_CreateObject();
            cJSON_AddStringToObject(b, "text", p);
            cJSON_AddStringToObject(b, "callback_data", eq + 1);
            cJSON_AddItemToArray(row, b);
        }
        if (end != '|') { cJSON_AddItemToArray(rows, row); row = end ? cJSON_CreateArray() : NULL; }
        p += n + (end ? 1 : 0);
    }
    cJSON_Delete(row);
    free(copy);
    cJSON *k = cJSON_CreateObject();
    cJSON_AddItemToObject(k, "inline_keyboard", rows);
    return k;
}

/* Sends to the owner, or edits message `edit` when it is not 0. Returns the message id, 0 when it failed. */
static int64_t say(conn_t *c, int64_t edit, const char *html, const char *keys, bool silent)
{
    if (g_cfg.owner == 0) return 0;
    cJSON *p = cJSON_CreateObject();
    cJSON_AddNumberToObject(p, "chat_id", (double)g_cfg.owner);
    if (edit) cJSON_AddNumberToObject(p, "message_id", (double)edit);
    cJSON_AddStringToObject(p, "text", html);
    cJSON_AddStringToObject(p, "parse_mode", "HTML");
    if (silent && !edit) cJSON_AddBoolToObject(p, "disable_notification", true);
    if (keys) cJSON_AddItemToObject(p, "reply_markup", keyboard(keys));
    int code;
    cJSON *j = call(c, edit ? "editMessageText" : "sendMessage", p, 15000, &code);
    if (j == NULL) return edit && code == 400 ? edit : 0; /* 400 on an edit: the text is the same already */
    int64_t id = (int64_t)cJSON_GetNumberValue(cJSON_GetObjectItem(cJSON_GetObjectItem(j, "result"), "message_id"));
    cJSON_Delete(j);
    return id;
}

/* ---------------------------------------------------------------- texts */

static void clock_of(uint32_t t, char out[9], bool seconds)
{
    if (t < 1700000000u) { strlcpy(out, "just now", 9); return; } /* the clock was not set yet */
    time_t v = t;
    struct tm tm;
    localtime_r(&v, &tm);
    strftime(out, 9, seconds ? "%H:%M:%S" : "%H:%M", &tm);
}

static void span(text_t *t, uint32_t s)
{
    if (s < 60) put(t, "%" PRIu32 " s", s);
    else if (s < 3600) put(t, "%" PRIu32 " min", s / 60);
    else put(t, "%" PRIu32 " h %" PRIu32 " min", s / 3600, s / 60 % 60);
}

static void panel(text_t *t)
{
    sense_state_t s;
    sense_get(&s);
    put(t, "<b>Prowler</b>\n\n");
    if (!s.armed) put(t, "⚪️ Guard off\n");
    else if (s.arm_in) put(t, "🟠 Guard on in %d s\n", s.arm_in);
    else if (s.snooze) { put(t, "🔕 Guard on, alerts quiet for "); span(t, (uint32_t)s.snooze); put(t, "\n"); }
    else put(t, "🔴 Guard on\n");
    if (s.calibrating) put(t, "Learning the room, %d%%\n", s.cal_pct);
    else if (!s.sensing) put(t, "⚠️ No readings from the router\n");
    else if (s.motion) {
        static const char *const HOW[] = {"", ": breathing", ": small", ": walking", ": fast"};
        put(t, "🏃 Movement now%s, ", HOW[s.activity]);
        span(t, (uint32_t)s.motion_s);
        put(t, "\n");
    } else if (s.breaths) put(t, "🧍 Someone seems to be there, still, about %d breaths a minute\n", s.breaths);
    else put(t, "Room is quiet\n");
    put(t, "\n");
    if (history_clock_ok()) {
        uint32_t now = (uint32_t)time(NULL);
        hist_event_t e;
        if (history_last(&e)) {
            char at[9];
            clock_of(e.start, at, false);
            put(t, "Last movement: %s, ", at);
            uint32_t ago = now > e.start ? now - e.start : 0;
            span(t, ago);
            put(t, " ago\n");
        }
        int n, sec;
        history_day(now, 0, &n, &sec);
        put(t, "Today: %d movement%s", n, n == 1 ? "" : "s");
        if (sec) { put(t, ", "); span(t, (uint32_t)sec); }
        put(t, "\n");
    }
}

static const char *panel_keys(void)
{
    sense_state_t s;
    sense_get(&s);
    return s.armed ? "Turn guard off=disarm|Quiet for 1 h=snooze\nToday=today|7 days=week\nSensor=sensor|Refresh=panel"
                   : "Turn guard on=arm|On now=armnow\nToday=today|7 days=week\nSensor=sensor|Refresh=panel";
}

static const char *bar(int v, int max)
{
    static const char *const B[] = {"·", "▁", "▂", "▃", "▄", "▅", "▆", "▇", "█"};
    if (v <= 0 || max <= 0) return B[0];
    int i = (v * 8 + max - 1) / max;
    return B[i > 8 ? 8 : i];
}

static void today(text_t *t)
{
    if (!history_clock_ok()) { put(t, "The clock is not set yet. Try again in a minute."); return; }
    uint32_t now = (uint32_t)time(NULL);
    static uint16_t h[HIST_HOURS];
    history_hours(now, h);
    time_t v = now;
    struct tm tm;
    localtime_r(&v, &tm);
    int n, sec, max = 0;
    history_day(now, 0, &n, &sec);
    for (int i = 0; i <= tm.tm_hour; i++) if (h[i] > max) max = h[i];
    put(t, "<b>Today</b>\n%d movement%s, ", n, n == 1 ? "" : "s");
    span(t, (uint32_t)sec);
    put(t, "\n\n<pre>");
    for (int hour = 0; hour < 24; hour++) put(t, "%s", hour <= tm.tm_hour ? bar(h[tm.tm_hour - hour], max) : " ");
    put(t, "\n0     6     12    18</pre>\n");
    static hist_event_t ev[HIST_EVENTS];
    int total = history_since(0, ev, HIST_EVENTS), shown = 0;
    for (int i = total - 1; i >= 0 && shown < 10; i--, shown++) {
        if (ev[i].start + 86400u < now) break;
        char at[9];
        clock_of(ev[i].start, at, false);
        put(t, "\n%s  ", at);
        span(t, ev[i].secs);
        if (ev[i].flags & 1) put(t, "  🔴");
    }
    if (shown) put(t, "\n\n🔴 while the guard was on");
}

static void week(text_t *t)
{
    if (!history_clock_ok()) { put(t, "The clock is not set yet. Try again in a minute."); return; }
    uint32_t now = (uint32_t)time(NULL);
    put(t, "<b>Last 7 days</b>\n\n<pre>");
    int secs[7], counts[7], max = 1;
    for (int d = 0; d < 7; d++) { history_day(now, d, &counts[d], &secs[d]); if (secs[d] > max) max = secs[d]; }
    for (int d = 6; d >= 0; d--) {
        time_t v = now - (uint32_t)d * 86400u;
        struct tm tm;
        localtime_r(&v, &tm);
        char day[8];
        strftime(day, sizeof(day), "%a", &tm);
        put(t, "%s  ", day);
        int w = secs[d] * 10 / max;
        for (int i = 0; i < 10; i++) put(t, "%s", i < w || (i == 0 && secs[d]) ? "█" : "░");
        put(t, "  %d min\n", secs[d] / 60);
    }
    put(t, "</pre>");
}

static void sensor(text_t *t)
{
    sense_state_t s;
    sense_get(&s);
    int8_t rssi = 0;
    uint8_t ch = 0;
    net_ap(NULL, &ch, &rssi);
    char ip[16];
    net_ip(ip);
    put(t, "<b>Sensor</b>\n\nSensitivity: %d of 10\nReadings: %d per second\nWi-Fi: %d dBm, channel %d\nAddress: <code>%s</code>\nSounds: %s\nDaily summary: %s\nVersion: %s, up ",
        g_cfg.sensitivity, s.pps, rssi, ch, ip, board_has_buzzer() ? (g_cfg.sound ? "on" : "off") : "no buzzer", g_cfg.summary ? "21:00" : "off",
        esp_app_get_description()->version);
    span(t, (uint32_t)(esp_timer_get_time() / 1000000));
    if (s.calibrating) put(t, "\n\nLearning the room, %d%%", s.cal_pct);
    else if (s.cal_noisy) put(t, "\n\n⚠️ Something moved during the last calibration. Calibrate again with the room empty.");
}

static const char *sensor_keys(void)
{
    return board_has_buzzer() ? "Less sensitive=less|More sensitive=more\nCalibrate=cal|Find it=find\nSignal beeps=track|Sounds=sound\nDaily summary=summary|Back=panel"
                              : "Less sensitive=less|More sensitive=more\nCalibrate=cal|Daily summary=summary\nBack=panel";
}

/* ---------------------------------------------------------------- commands */

static char s_text[2600]; /* only the command task builds long texts */

static void show(conn_t *c, int64_t edit, const char *what)
{
    text_t t = {s_text, sizeof(s_text), 0};
    const char *keys;
    if (!strcmp(what, "today")) { today(&t); keys = "7 days=week|Back=panel"; }
    else if (!strcmp(what, "week")) { week(&t); keys = "Today=today|Back=panel"; }
    else if (!strcmp(what, "sensor")) { sensor(&t); keys = sensor_keys(); }
    else { panel(&t); keys = panel_keys(); }
    say(c, edit, s_text, keys, true);
}

/* One word of what to do, from a command or a button. Returns the page to show and sets a short answer. */
static const char *act(const char *w, const char **answer)
{
    *answer = "";
    if (!strcmp(w, "arm")) { sense_arm(ARM_DELAY_S); *answer = "Guard on in 60 seconds"; return "panel"; }
    if (!strcmp(w, "armnow")) { sense_arm(0); *answer = "Guard on"; return "panel"; }
    if (!strcmp(w, "disarm")) { sense_disarm(); *answer = "Guard off"; return "panel"; }
    if (!strcmp(w, "snooze")) { sense_snooze(3600); *answer = "Alerts quiet for 1 hour"; return "panel"; }
    if (!strcmp(w, "less") || !strcmp(w, "more")) {
        sense_set_sensitivity(g_cfg.sensitivity + (w[0] == 'm' ? 1 : -1));
        return "sensor";
    }
    if (!strcmp(w, "cal") || !strcmp(w, "calibrate")) { sense_calibrate(30); *answer = "Leave the room now. Learning starts in 30 seconds."; return "sensor"; }
    if (!strcmp(w, "find")) { board_play(SND_FIND); *answer = board_has_buzzer() ? "Beeping" : "This board has no buzzer"; return "sensor"; }
    if (!strcmp(w, "track")) {
        bool stop = board_tracking() > 0;
        board_track(stop ? 0 : 120);
        *answer = !board_has_buzzer() ? "This board has no buzzer" : stop ? "Signal beeps off" : "Beeping for 2 minutes: faster means closer to the router";
        return "sensor";
    }
    if (!strcmp(w, "sound")) { g_cfg.sound = !g_cfg.sound; cfg_save(); return "sensor"; }
    if (!strcmp(w, "summary")) { g_cfg.summary = !g_cfg.summary; cfg_save(); return "sensor"; }
    if (!strcmp(w, "today") || !strcmp(w, "week") || !strcmp(w, "sensor")) return w;
    return "panel";
}

static void on_message(conn_t *c, const cJSON *m)
{
    const cJSON *chat = cJSON_GetObjectItem(m, "chat");
    int64_t from = (int64_t)cJSON_GetNumberValue(cJSON_GetObjectItem(chat, "id"));
    const char *text = cJSON_GetStringValue(cJSON_GetObjectItem(m, "text"));
    const char *type = cJSON_GetStringValue(cJSON_GetObjectItem(chat, "type"));
    if (text == NULL || from == 0 || type == NULL || strcmp(type, "private") != 0) return;
    if (g_cfg.owner == 0) {
        /* Not paired: the only message that counts is the code. Five wrong ones make a new code. */
        static int wrong;
        if (g_cfg.code[0] && strstr(text, g_cfg.code)) {
            g_cfg.owner = from;
            g_cfg.code[0] = 0;
            wrong = 0;
            cfg_save();
            s_state = TG_ON;
            show(c, 0, "panel");
        } else if (strncmp(text, "/start", 6) != 0 || strlen(text) > 7) {
            if (++wrong >= 5) { wrong = 0; cfg_new_code(); cfg_save(); }
        }
        return;
    }
    if (from != g_cfg.owner) return;
    char w[16] = "";
    if (text[0] == '/') {
        size_t n = strcspn(text + 1, " @\n");
        if (n >= sizeof(w)) n = sizeof(w) - 1;
        memcpy(w, text + 1, n);
        w[n] = 0;
    }
    const char *answer;
    const char *page = act(w, &answer);
    if (answer[0]) say(c, 0, answer, NULL, true);
    show(c, 0, page);
}

static void on_button(conn_t *c, const cJSON *q)
{
    int64_t from = (int64_t)cJSON_GetNumberValue(cJSON_GetObjectItem(cJSON_GetObjectItem(q, "from"), "id"));
    const char *data = cJSON_GetStringValue(cJSON_GetObjectItem(q, "data"));
    const char *id = cJSON_GetStringValue(cJSON_GetObjectItem(q, "id"));
    const cJSON *msg = cJSON_GetObjectItem(q, "message");
    int64_t mid = (int64_t)cJSON_GetNumberValue(cJSON_GetObjectItem(msg, "message_id"));
    if (g_cfg.owner == 0 || from != g_cfg.owner || data == NULL || id == NULL) return;
    bool on_alert = data[0] == '!'; /* pressed under an alert: keep the alert, answer below it */
    const char *answer;
    const char *page = act(on_alert ? data + 1 : data, &answer);
    cJSON *p = cJSON_CreateObject();
    cJSON_AddStringToObject(p, "callback_query_id", id);
    if (answer[0]) cJSON_AddStringToObject(p, "text", answer);
    cJSON_Delete(call(c, "answerCallbackQuery", p, 15000, NULL));
    show(c, on_alert ? 0 : mid, page);
}

static void introduce(conn_t *c)
{
    static const char *const CMD[][2] = {
        {"status", "What is happening now"}, {"arm", "Guard on in 60 seconds"}, {"armnow", "Guard on at once"}, {"disarm", "Guard off"},
        {"snooze", "No alerts for 1 hour"}, {"today", "Movement today"}, {"week", "Movement in the last 7 days"},
        {"calibrate", "Learn the empty room again"}, {"sensor", "Sensitivity, signal and sounds"}, {"find", "Beep to find the sensor"}, {"track", "Beeps that speed up near the router"}};
    cJSON *list = cJSON_CreateArray();
    for (size_t i = 0; i < sizeof(CMD) / sizeof(CMD[0]); i++) {
        cJSON *o = cJSON_CreateObject();
        cJSON_AddStringToObject(o, "command", CMD[i][0]);
        cJSON_AddStringToObject(o, "description", CMD[i][1]);
        cJSON_AddItemToArray(list, o);
    }
    cJSON *p = cJSON_CreateObject();
    cJSON_AddItemToObject(p, "commands", list);
    cJSON_Delete(call(c, "setMyCommands", p, 15000, NULL));
}

static void wait_online(void) { while (!net_online() || g_cfg.token[0] == 0) { if (g_cfg.token[0] == 0) s_state = TG_OFF; vTaskDelay(pdMS_TO_TICKS(500)); } }

static void poll_task(void *arg)
{
    (void)arg;
    conn_t c = {0};
    uint32_t gen = s_gen - 1;
    int64_t offset = 0;
    int fails = 0;
    bool known = false;
    for (;;) {
        wait_online();
        if (gen != s_gen) { gen = s_gen; offset = 0; known = false; s_state = TG_CONNECTING; hang_up(&c); }
        int code = 0;
        if (!known) {
            cJSON *j = call(&c, "getMe", NULL, 15000, &code);
            if (j == NULL) {
                if (code == 401 || code == 404) s_state = TG_REFUSED;
                for (int i = 0; i < 20 && gen == s_gen; i++) vTaskDelay(pdMS_TO_TICKS(500));
                continue;
            }
            const char *name = cJSON_GetStringValue(cJSON_GetObjectItem(cJSON_GetObjectItem(j, "result"), "username"));
            if (name && strcmp(name, g_cfg.bot) != 0) { strlcpy(g_cfg.bot, name, sizeof(g_cfg.bot)); cfg_save(); }
            cJSON_Delete(j);
            introduce(&c);
            known = true;
        }
        s_state = g_cfg.owner ? TG_ON : TG_PAIRING;
        cJSON *p = cJSON_CreateObject();
        cJSON_AddNumberToObject(p, "timeout", POLL_S);
        cJSON_AddNumberToObject(p, "limit", 5);
        if (offset) cJSON_AddNumberToObject(p, "offset", (double)offset);
        cJSON *kinds = cJSON_AddArrayToObject(p, "allowed_updates");
        cJSON_AddItemToArray(kinds, cJSON_CreateString("message"));
        cJSON_AddItemToArray(kinds, cJSON_CreateString("callback_query"));
        cJSON *j = call(&c, "getUpdates", p, (POLL_S + 10) * 1000, &code);
        if (j == NULL) {
            if (c.full) { /* a message too long to read: step over it */
                char *id = strstr(c.buf, "\"update_id\":");
                if (id) offset = strtoll(id + 12, NULL, 10) + 1;
                continue;
            }
            fails++;
            if (code == 401) { s_state = TG_REFUSED; known = false; }
            else if (code == 0) s_state = TG_CONNECTING;
            vTaskDelay(pdMS_TO_TICKS(fails > 5 ? 15000 : 2000));
            continue;
        }
        fails = 0;
        const cJSON *u;
        cJSON_ArrayForEach(u, cJSON_GetObjectItem(j, "result")) {
            offset = (int64_t)cJSON_GetNumberValue(cJSON_GetObjectItem(u, "update_id")) + 1;
            const cJSON *m = cJSON_GetObjectItem(u, "message"), *q = cJSON_GetObjectItem(u, "callback_query");
            if (m) on_message(&c, m);
            else if (q) on_button(&c, q);
        }
        cJSON_Delete(j);
    }
}

/* ---------------------------------------------------------------- alerts */

static struct { int64_t msg; uint32_t start, end; } s_alert;

static bool deliver(conn_t *c, const note_t *n)
{
    char buf[420];
    text_t t = {buf, sizeof(buf), 0};
    char at[9], to[9];
    switch (n->what) {
    case N_MOTION:
        if (s_alert.msg && s_alert.end && n->a >= s_alert.end && n->a - s_alert.end < MERGE_S) {
            /* It goes on: the same message, without another ping */
            clock_of(s_alert.start, at, true);
            put(&t, "🔴 <b>Movement</b>\nSince %s, still going on", at);
            return say(c, s_alert.msg, buf, "Turn guard off=!disarm|Quiet for 1 h=!snooze", false) != 0;
        }
        clock_of(n->a, at, true);
        put(&t, "🔴 <b>Movement detected</b>\n%s", at);
        s_alert.msg = say(c, 0, buf, "Turn guard off=!disarm|Quiet for 1 h=!snooze", false);
        s_alert.start = n->a;
        s_alert.end = 0;
        return s_alert.msg != 0;
    case N_MOTION_END:
        if (s_alert.msg == 0) return true;
        s_alert.end = n->a + n->b;
        clock_of(s_alert.start, at, true);
        clock_of(s_alert.end, to, true);
        put(&t, "🔴 <b>Movement</b>\n%s to %s, ", at, to);
        span(&t, s_alert.end - s_alert.start);
        put(&t, "\nStrength %" PRIu32 " of 100", n->c);
        return say(c, s_alert.msg, buf, "Turn guard off=!disarm|Quiet for 1 h=!snooze", false) != 0;
    case N_STUCK:
        put(&t, "Movement has not stopped for 10 minutes. A fan, curtain or air conditioner can cause this. If the room is empty, calibrate with it running.");
        return say(c, 0, buf, "Calibrate=!cal|Status=!panel", true) != 0;
    case N_BLIND:
        put(&t, "⚠️ The sensor is online but gets no readings from the router, so it cannot see movement right now.");
        return say(c, 0, buf, "Status=!panel", false) != 0;
    case N_SEEING:
        put(&t, "Readings are back. The sensor is watching again.");
        return say(c, 0, buf, NULL, true) != 0;
    case N_CALIBRATED:
        put(&t, n->a ? "Calibrated, but something moved while it was learning. For fewer false alarms, calibrate again with the room empty." : "Calibrated. The sensor knows the empty room now.");
        return say(c, 0, buf, n->a ? "Calibrate again=!cal" : NULL, true) != 0;
    case N_BACK:
        put(&t, "Back online after ");
        span(&t, n->a);
        put(&t, ". Movement during that time was not reported live.");
        return say(c, 0, buf, NULL, true) != 0;
    }
    return true;
}

static void daily(conn_t *c)
{
    static int done_day = -1;
    if (!g_cfg.summary || g_cfg.owner == 0 || !history_clock_ok()) return;
    time_t now = time(NULL);
    struct tm tm;
    localtime_r(&now, &tm);
    if (tm.tm_hour != 21 || tm.tm_min > 5 || tm.tm_yday == done_day) return;
    done_day = tm.tm_yday;
    int n, sec, n1, sec1;
    history_day((uint32_t)now, 0, &n, &sec);
    history_day((uint32_t)now, 1, &n1, &sec1);
    char buf[256];
    text_t t = {buf, sizeof(buf), 0};
    put(&t, "<b>Today so far</b>\n%d movement%s, ", n, n == 1 ? "" : "s");
    span(&t, (uint32_t)sec);
    put(&t, "\nYesterday: %d, ", n1);
    span(&t, (uint32_t)sec1);
    say(c, 0, buf, "Today=!today|7 days=!week", true);
}

static void send_task(void *arg)
{
    (void)arg;
    conn_t c = {0};
    note_t n;
    for (;;) {
        if (xQueueReceive(s_q, &n, pdMS_TO_TICKS(20000)) != pdTRUE) {
            hang_up(&c); /* idle: give the memory back */
            if (net_online() && g_cfg.token[0]) {
                uint32_t out = net_take_outage();
                if (out >= 180) { note_t b = {N_BACK, out, 0, 0}; deliver(&c, &b); }
                daily(&c);
            }
            continue;
        }
        if (g_cfg.token[0] == 0 || g_cfg.owner == 0) continue;
        /* Keep trying for ten minutes: an alert must survive a short outage */
        int64_t give_up = esp_timer_get_time() + 600LL * 1000000;
        for (int k = 0; !net_online() || !deliver(&c, &n); k++) {
            if (esp_timer_get_time() > give_up || (n.what != N_MOTION && k > 20)) break;
            vTaskDelay(pdMS_TO_TICKS(k < 5 ? 1500 : 6000));
        }
    }
}

void tg_notify(notice_t what, uint32_t a, uint32_t b, uint32_t c)
{
    note_t n = {what, a, b, c};
    if (s_q) xQueueSend(s_q, &n, 0);
}

tg_state_t tg_state(void) { return s_state; }

const char *tg_state_name(void)
{
    static const char *const N[] = {"off", "connecting", "pairing", "on", "refused"};
    return N[s_state];
}

void tg_restart(void)
{
    s_alert.msg = 0;
    s_gen++;
}

void tg_start(void)
{
    s_q = xQueueCreate(16, sizeof(note_t));
    xTaskCreate(poll_task, "tg_poll", 10240, NULL, 4, NULL);
    xTaskCreate(send_task, "tg_send", 10240, NULL, 5, NULL);
}
