#include "api.h"

#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "board.h"
#include "cfg.h"
#include "esp_app_desc.h"
#include "esp_http_server.h"
#include "esp_random.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "history.h"
#include "mbedtls/md.h"
#include "net.h"
#include "sense.h"
#include "tg.h"

#define BODY_MAX 512
#define EVENTS_PER_PAGE 60

static char s_boot[17];     /* new at every start, so an old request can never be replayed */
static volatile uint32_t s_requests;
static int64_t s_last_n;    /* highest request number seen since then */

static void sign(const char *a, const char *b, const char *c, const char *d, const char *body, size_t len, char out[65])
{
    uint8_t mac[32];
    mbedtls_md_context_t ctx;
    mbedtls_md_init(&ctx);
    mbedtls_md_setup(&ctx, mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), 1);
    mbedtls_md_hmac_starts(&ctx, (const uint8_t *)g_cfg.key, strlen(g_cfg.key));
    const char *const part[] = {a, b, c, d};
    for (int i = 0; i < 4; i++) {
        mbedtls_md_hmac_update(&ctx, (const uint8_t *)part[i], strlen(part[i]));
        mbedtls_md_hmac_update(&ctx, (const uint8_t *)"\n", 1);
    }
    mbedtls_md_hmac_update(&ctx, (const uint8_t *)body, len);
    mbedtls_md_hmac_finish(&ctx, mac);
    mbedtls_md_free(&ctx);
    for (int i = 0; i < 32; i++) sprintf(out + 2 * i, "%02x", mac[i]);
}

static bool same(const char *a, const char *b)
{
    size_t n = strlen(a);
    if (n != strlen(b)) return false;
    uint8_t d = 0;
    for (size_t i = 0; i < n; i++) d |= (uint8_t)(a[i] ^ b[i]);
    return d == 0;
}

static esp_err_t refuse(httpd_req_t *r, const char *status, const char *why)
{
    char b[96];
    snprintf(b, sizeof(b), "{\"error\":\"%s\",\"boot\":\"%s\"}", why, s_boot);
    httpd_resp_set_status(r, status);
    httpd_resp_set_type(r, "application/json");
    return httpd_resp_sendstr(r, b);
}

/* Checks the signature. On success nr holds the request number for the signed answer. */
static bool allowed(httpd_req_t *r, const char *method, const char *body, size_t len, char nr[24])
{
    s_requests++;
    char sig[72] = "", want[65];
    if (httpd_req_get_hdr_value_str(r, "X-Prowler-N", nr, 24) != ESP_OK ||
        httpd_req_get_hdr_value_str(r, "X-Prowler-S", sig, sizeof(sig)) != ESP_OK) {
        refuse(r, "401 Unauthorized", "unsigned");
        return false;
    }
    sign(s_boot, method, r->uri, nr, body, len, want);
    if (!same(sig, want)) { refuse(r, "401 Unauthorized", "signature"); return false; }
    int64_t n = strtoll(nr, NULL, 10);
    if (n <= s_last_n) { refuse(r, "409 Conflict", "replay"); return false; }
    s_last_n = n;
    return true;
}

static esp_err_t answer(httpd_req_t *r, cJSON *j, const char *nr)
{
    char *s = cJSON_PrintUnformatted(j);
    cJSON_Delete(j);
    if (s == NULL) return refuse(r, "500 Internal Server Error", "memory");
    char sig[65];
    sign(s_boot, "answer", r->uri, nr, s, strlen(s), sig);
    httpd_resp_set_type(r, "application/json");
    httpd_resp_set_hdr(r, "Cache-Control", "no-store");
    httpd_resp_set_hdr(r, "X-Prowler-S", sig);
    esp_err_t e = httpd_resp_sendstr(r, s);
    free(s);
    return e;
}

uint32_t api_requests(void) { return s_requests; }

static esp_err_t get_hello(httpd_req_t *r)
{
    s_requests++;
    httpd_resp_set_hdr(r, "Access-Control-Allow-Origin", "*"); /* the flasher page checks the way here; nothing secret in this answer */
    char b[128];
    snprintf(b, sizeof(b), "{\"app\":\"prowler\",\"id\":\"%s\",\"version\":\"%s\",\"boot\":\"%s\"}", net_id(), esp_app_get_description()->version, s_boot);
    httpd_resp_set_type(r, "application/json");
    return httpd_resp_sendstr(r, b);
}

cJSON *api_status(void)
{
    sense_state_t s;
    sense_get(&s);
    int8_t rssi = 0;
    uint8_t ch = 0;
    net_ap(NULL, &ch, &rssi);
    if (sense_rssi()) rssi = (int8_t)sense_rssi(); /* fresher */
    char ip[16];
    net_ip(ip);
    cJSON *j = cJSON_CreateObject();
    cJSON_AddStringToObject(j, "id", net_id());
    cJSON_AddStringToObject(j, "version", esp_app_get_description()->version);
    cJSON_AddStringToObject(j, "ip", ip);
    cJSON_AddStringToObject(j, "ssid", g_cfg.ssid);
    cJSON_AddNumberToObject(j, "now", history_clock_ok() ? (double)time(NULL) : 0);
    cJSON_AddNumberToObject(j, "up", (double)(esp_timer_get_time() / 1000000));
    cJSON_AddBoolToObject(j, "online", net_online());
    cJSON_AddBoolToObject(j, "sensing", s.sensing);
    cJSON_AddBoolToObject(j, "motion", s.motion);
    cJSON_AddNumberToObject(j, "motion_s", s.motion_s);
    cJSON_AddBoolToObject(j, "armed", s.armed);
    cJSON_AddNumberToObject(j, "arm_in", s.arm_in);
    cJSON_AddNumberToObject(j, "snooze", s.snooze);
    cJSON_AddBoolToObject(j, "calibrating", s.calibrating);
    cJSON_AddNumberToObject(j, "cal_pct", s.cal_pct);
    cJSON_AddBoolToObject(j, "cal_noisy", s.cal_noisy);
    cJSON_AddNumberToObject(j, "level", s.level);
    cJSON_AddNumberToObject(j, "activity", s.activity);
    cJSON_AddNumberToObject(j, "breaths", s.breaths);
    cJSON_AddNumberToObject(j, "echo", s.echo);
    cJSON_AddNumberToObject(j, "speed", s.speed);
    cJSON_AddNumberToObject(j, "sensitivity", g_cfg.sensitivity);
    cJSON_AddNumberToObject(j, "pps", s.pps);
    cJSON_AddNumberToObject(j, "rssi", rssi);
    cJSON_AddNumberToObject(j, "channel", ch);
    cJSON_AddBoolToObject(j, "buzzer", board_has_buzzer());
    cJSON_AddNumberToObject(j, "tracking", board_tracking());
    cJSON_AddBoolToObject(j, "sound", g_cfg.sound);
    cJSON_AddBoolToObject(j, "summary", g_cfg.summary);
    cJSON_AddStringToObject(j, "telegram", tg_state_name());
    cJSON_AddStringToObject(j, "bot", g_cfg.bot);
    hist_event_t e;
    cJSON_AddNumberToObject(j, "seq", history_last(&e) ? e.seq : 0);
    cJSON_AddNumberToObject(j, "ticks", s.ticks);
    cJSON *t = cJSON_AddArrayToObject(j, "trace");
    for (int i = 0; i < TRACE_LEN; i++) cJSON_AddItemToArray(t, cJSON_CreateNumber(s.trace[i]));
    return j;
}

static esp_err_t get_status(httpd_req_t *r)
{
    char nr[24];
    return allowed(r, "GET", "", 0, nr) ? answer(r, api_status(), nr) : ESP_OK;
}

static esp_err_t get_events(httpd_req_t *r)
{
    char nr[24], q[48] = "", v[16] = "";
    if (!allowed(r, "GET", "", 0, nr)) return ESP_OK;
    if (httpd_req_get_url_query_str(r, q, sizeof(q)) == ESP_OK) httpd_query_key_value(q, "since", v, sizeof(v));
    static hist_event_t ev[EVENTS_PER_PAGE];
    int n = history_since((uint32_t)strtoul(v, NULL, 10), ev, EVENTS_PER_PAGE);
    cJSON *j = cJSON_CreateObject(), *a = cJSON_AddArrayToObject(j, "events");
    for (int i = 0; i < n; i++) {
        const double x[] = {ev[i].seq, ev[i].start, ev[i].secs, ev[i].peak, ev[i].flags};
        cJSON_AddItemToArray(a, cJSON_CreateDoubleArray(x, 5));
    }
    cJSON_AddBoolToObject(j, "more", n == EVENTS_PER_PAGE);
    return answer(r, j, nr);
}

static void hex(const uint8_t *v, int n, char *out)
{
    for (int i = 0; i < n; i++) sprintf(out + 2 * i, "%02x", v[i]);
}

static esp_err_t get_spectrum(httpd_req_t *r)
{
    char nr[24], q[48] = "", v[16] = "", text[MOTION_TONES * 2 + 1];
    if (!allowed(r, "GET", "", 0, nr)) return ESP_OK;
    if (httpd_req_get_url_query_str(r, q, sizeof(q)) == ESP_OK) httpd_query_key_value(q, "since", v, sizeof(v));
    static spectrum_row_t rows[SPECTRUM_ROWS];
    int n = sense_spectrum((uint32_t)strtoul(v, NULL, 10), rows);
    uint8_t ch = 0;
    net_ap(NULL, &ch, NULL);
    cJSON *j = cJSON_CreateObject();
    cJSON_AddNumberToObject(j, "mhz", ch == 14 ? 2484 : ch ? 2407 + 5 * ch : 0);
    cJSON *a = cJSON_AddArrayToObject(j, "rows");
    for (int i = 0; i < n; i++) {
        cJSON *o = cJSON_CreateObject();
        cJSON_AddNumberToObject(o, "tick", rows[i].tick);
        hex(rows[i].amp, MOTION_TONES, text);
        cJSON_AddStringToObject(o, "amp", text);
        hex(rows[i].dev, MOTION_TONES, text);
        cJSON_AddStringToObject(o, "dev", text);
        hex(rows[i].fast, BODY_BINS, text);
        cJSON_AddStringToObject(o, "fast", text);
        cJSON_AddItemToArray(a, o);
    }
    sense_debug_t d;
    frames_t f;
    sense_debug(&d);
    sense_frames(&f);
    const float n16[] = {d.score, d.base, d.limit, d.level[0], d.level[1], d.level_base, (float)d.which, d.quiet, d.level_quiet[0], d.level_quiet[1], d.speed_now, (float)d.calm_n,
        (float)f.router, (float)f.ack, (float)f.other, (float)f.feed};
    cJSON_AddItemToObject(j, "debug", cJSON_CreateFloatArray(n16, sizeof(n16) / sizeof(n16[0])));
    return answer(r, j, nr);
}

static int num(const cJSON *a, const char *k, int fallback)
{
    const cJSON *v = cJSON_GetObjectItem(a, k);
    return cJSON_IsNumber(v) ? v->valueint : fallback;
}

bool api_command(const char *cmd, const cJSON *a)
{
    if (!strcmp(cmd, "arm")) sense_arm(num(a, "delay", ARM_DELAY_S));
    else if (!strcmp(cmd, "disarm")) sense_disarm();
    else if (!strcmp(cmd, "snooze")) sense_snooze(num(a, "seconds", 3600));
    else if (!strcmp(cmd, "calibrate")) sense_calibrate(num(a, "delay", 10));
    else if (!strcmp(cmd, "sensitivity")) sense_set_sensitivity(num(a, "value", 5));
    else if (!strcmp(cmd, "sound")) { g_cfg.sound = num(a, "on", 1) != 0; cfg_save(); }
    else if (!strcmp(cmd, "summary")) { g_cfg.summary = num(a, "on", 1) != 0; cfg_save(); }
    else if (!strcmp(cmd, "find")) board_play(SND_FIND);
    else if (!strcmp(cmd, "track")) board_track(num(a, "seconds", 120));
    else if (!strcmp(cmd, "clear")) history_clear();
    else return false;
    return true;
}

static esp_err_t post_command(httpd_req_t *r)
{
    char body[BODY_MAX + 1], nr[24];
    if (r->content_len > BODY_MAX) return refuse(r, "413 Content Too Large", "size");
    size_t got = 0;
    while (got < r->content_len) {
        int n = httpd_req_recv(r, body + got, r->content_len - got);
        if (n <= 0) return ESP_FAIL;
        got += (size_t)n;
    }
    body[got] = 0;
    if (!allowed(r, "POST", body, got, nr)) return ESP_OK;
    cJSON *j = cJSON_ParseWithLength(body, got);
    const char *cmd = cJSON_GetStringValue(cJSON_GetObjectItem(j, "cmd"));
    bool ok = cmd && api_command(cmd, j);
    cJSON_Delete(j);
    return ok ? answer(r, api_status(), nr) : refuse(r, "400 Bad Request", "command");
}

void api_start(void)
{
    snprintf(s_boot, sizeof(s_boot), "%08" PRIx32 "%08" PRIx32, esp_random(), esp_random());
    httpd_config_t c = HTTPD_DEFAULT_CONFIG();
    c.stack_size = 7168;
    c.max_open_sockets = 4; /* one phone; the rest of the sockets are for Telegram, ping and mDNS */
    c.lru_purge_enable = true;
    httpd_handle_t s;
    ESP_ERROR_CHECK(httpd_start(&s, &c));
    const httpd_uri_t u[] = {
        {.uri = "/api/hello", .method = HTTP_GET, .handler = get_hello},
        {.uri = "/api/status", .method = HTTP_GET, .handler = get_status},
        {.uri = "/api/events", .method = HTTP_GET, .handler = get_events},
        {.uri = "/api/spectrum", .method = HTTP_GET, .handler = get_spectrum},
        {.uri = "/api/command", .method = HTTP_POST, .handler = post_command},
    };
    for (size_t i = 0; i < sizeof(u) / sizeof(u[0]); i++) ESP_ERROR_CHECK(httpd_register_uri_handler(s, &u[i]));
}
