#include "sense.h"

#include <math.h>
#include <string.h>
#include <time.h>

#include "board.h"
#include "cfg.h"
#include "esp_csi_gain_ctrl.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "esp_wifi.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "history.h"
#include "motion.h"
#include "net.h"
#include "lwip/sockets.h"
#include "ping/ping_sock.h"
#include "sdkconfig.h"
#include "tg.h"

static const char *TAG = "sense";

#define EVAL_MS 250
#define CAL_EVALS 120                 /* 30 s */
#define BLIND_AFTER_S 120
#define STUCK_AFTER_S 600
#define READING_BYTES (MOTION_SC * 2)

typedef struct {
    uint8_t cls;  /* kind of packet: each has its own signal shape */
    uint8_t skip;
    uint8_t len;
    uint8_t rate, agc;
    int8_t fft, rssi;
    uint32_t ms;
    int8_t iq[READING_BYTES];
} reading_t;

static QueueHandle_t s_q;
static SemaphoreHandle_t s_lock;
static uint8_t s_bssid[6], s_mac[6];
static volatile uint16_t s_other;  /* packets from the router that name another receiver */
static volatile bool s_any;        /* take those too: this chip or router does not fill the receiver in */
static volatile struct { uint32_t router, ack, other; } s_n; /* packets seen, by kind */
static frames_t s_frames;     /* the same, for the last second */
static volatile int s_rssi16; /* dBm times 16 */
static volatile int64_t s_rssi_at;
static motion_window_t s_win; /* 17 KB, so not on a stack */
static motion_levels_t s_lev;
static body_t s_body; /* 14 KB */
static motion_cal_t s_cal;
static motion_detector_t s_det;
static sense_state_t S;
static int64_t s_arm_at, s_snooze_until, s_cal_at; /* microseconds since boot, 0 = none */
static bool s_cal_running;

static spectrum_row_t s_rows[SPECTRUM_ROWS];
static int s_row_n;               /* rows made since boot */
static volatile int64_t s_asked;  /* when a phone last wanted the spectrum */

#define LOCK() xSemaphoreTake(s_lock, portMAX_DELAY)
#define UNLOCK() xSemaphoreGive(s_lock)

/* Runs in the Wi-Fi task: copy and leave */
static void on_csi(void *ctx, wifi_csi_info_t *i)
{
    (void)ctx;
    if (i == NULL || i->buf == NULL || i->len < 32) return;
    /* An ACK (14 bytes) or block ACK (32) names only its receiver, and only our router confirms our packets */
    int size = (int)i->rx_ctrl.sig_len;
    bool ack = (size == 14 || size == 32) && (memcmp(i->dmac, s_mac, 6) == 0 || memcmp(i->mac, s_mac, 6) == 0);
    if (!ack && memcmp(i->mac, s_bssid, 6) != 0) { s_n.other++; return; }
    if (ack) s_n.ack++; else s_n.router++;
    int64_t now = esp_timer_get_time();
    int v = i->rx_ctrl.rssi * 16;
    s_rssi16 = now - s_rssi_at > 1000000 ? v : s_rssi16 + (v - s_rssi16) / 8;
    s_rssi_at = now;
    if (!ack && memcmp(i->dmac, s_mac, 6) != 0) {
        s_other++;
        if (!s_any) return;
    }
    reading_t r;
    r.len = i->len > READING_BYTES ? READING_BYTES : (uint8_t)i->len;
    r.skip = i->first_word_invalid ? 4 : 0;
#if CONFIG_IDF_TARGET_ESP32C5
    r.cls = (uint8_t)i->rx_ctrl.cur_bb_format;
#else
    r.cls = (uint8_t)(i->rx_ctrl.sig_mode | i->rx_ctrl.cwb << 2 | (i->rx_ctrl.stbc ? 8 : 0));
#endif
    if (ack) r.cls = size == 14 ? 15 : 14;
    r.ms = (uint32_t)(now / 1000);
    r.rssi = (int8_t)i->rx_ctrl.rssi;
    r.rate = (uint8_t)i->rx_ctrl.rate;
    r.agc = 0;
    r.fft = 0;
    esp_csi_gain_ctrl_get_rx_gain(&i->rx_ctrl, &r.agc, &r.fft);
    memcpy(r.iq, i->buf, r.len);
    xQueueSend(s_q, &r, 0);
}

static void csi_on(void)
{
    esp_wifi_get_mac(WIFI_IF_STA, s_mac);
#if CONFIG_IDF_TARGET_ESP32C5
    wifi_csi_config_t c = {
        .enable = 1,
        .acquire_csi_legacy = 1,
        .acquire_csi_force_lltf = 1, /* the same 53 subcarriers for every kind of packet */
        .acquire_csi_ht20 = 1,
        .acquire_csi_su = 1,
        .val_scale_cfg = 0,
        .dump_ack_en = 1,
    };
#else
    wifi_csi_config_t c = {
        .lltf_en = true,
        .htltf_en = false,
        .stbc_htltf2_en = false,
        .ltf_merge_en = true,
        .channel_filter_en = false,
        .manu_scale = false,
        .dump_ack_en = true,
    };
#endif
    ESP_ERROR_CHECK_WITHOUT_ABORT(esp_wifi_set_csi_config(&c));
    ESP_ERROR_CHECK_WITHOUT_ABORT(esp_wifi_set_csi_rx_cb(on_csi, NULL));
    ESP_ERROR_CHECK_WITHOUT_ABORT(esp_wifi_set_csi(true));
}

/*
 * Readings come from the router's packets, so it needs a reason to send some. Routers count pings and may take many of
 * them for an attack (TP-Link: "ICMP-FLOOD filtering", which then blocks the sender). So there are only a few pings.
 * The rest are tiny UDP packets that need no answer at all: every packet is confirmed over the air with an ACK, and
 * the ACK carries a reading too. If ACKs give nothing on this router, small DNS questions it can answer itself are next.
 */
typedef enum { FEED_ACK, FEED_DNS, FEED_PING } feed_t;
static volatile feed_t s_feed;
static esp_ping_handle_t s_ping;
static uint32_t s_ping_gw;
static int s_ping_hz;

static void ping_follow(void)
{
    uint32_t gw = net_online() ? net_gateway() : 0;
    int hz = s_feed == FEED_PING ? 25 : 8;
    if (gw == s_ping_gw && hz == s_ping_hz) return;
    if (s_ping) {
        esp_ping_stop(s_ping);
        esp_ping_delete_session(s_ping);
        s_ping = NULL;
    }
    if (gw != s_ping_gw) s_feed = FEED_ACK; /* another router: start over */
    s_ping_gw = gw;
    s_ping_hz = hz;
    if (gw == 0) return;
    esp_ping_config_t pc = ESP_PING_DEFAULT_CONFIG();
    pc.count = ESP_PING_COUNT_INFINITE;
    pc.interval_ms = (uint32_t)(1000 / hz);
    pc.timeout_ms = 100;
    pc.data_size = 1;
    pc.task_stack_size = 3072;
    ip_addr_set_ip4_u32(&pc.target_addr, gw);
    esp_ping_callbacks_t cb = {0};
    if (esp_ping_new_session(&pc, &cb, &s_ping) == ESP_OK) esp_ping_start(s_ping);
    else s_ping_gw = 0; /* try again on the next round */
}

static void feed_task(void *arg)
{
    (void)arg;
    /* "What is the address of localhost?": a router answers that by itself */
    static const uint8_t DNS[] = {0x50, 0x72, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 9, 'l', 'o', 'c', 'a', 'l', 'h', 'o', 's', 't', 0, 0, 1, 0, 1};
    int fd = -1;
    uint8_t bin[64];
    for (;;) {
        uint32_t gw = net_online() ? net_gateway() : 0;
        if (gw == 0) {
            if (fd >= 0) { close(fd); fd = -1; }
            vTaskDelay(pdMS_TO_TICKS(300));
            continue;
        }
        if (fd < 0) {
            fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
            if (fd < 0) { vTaskDelay(pdMS_TO_TICKS(1000)); continue; }
            int tos = 0xC0; /* voice class: sent one by one, so each packet gets its own ACK */
            setsockopt(fd, IPPROTO_IP, IP_TOS, &tos, sizeof(tos));
        }
        bool dns = s_feed == FEED_DNS;
        struct sockaddr_in to = {.sin_family = AF_INET, .sin_port = htons(dns ? 53 : 9), .sin_addr.s_addr = gw}; /* 9 = discard */
        if (dns) sendto(fd, DNS, sizeof(DNS), MSG_DONTWAIT, (struct sockaddr *)&to, sizeof(to));
        else sendto(fd, "p", 1, MSG_DONTWAIT, (struct sockaddr *)&to, sizeof(to));
        while (recv(fd, bin, sizeof(bin), MSG_DONTWAIT) > 0) {}
        vTaskDelay(pdMS_TO_TICKS(1000 / CONFIG_PROWLER_RATE_HZ));
    }
}

/* Eight poor seconds in a row: try the next way to get readings. The last one stays. */
static void feed_judge(int per_second)
{
    static int poor;
    poor = net_online() && per_second < 18 ? poor + 1 : 0;
    if (poor >= 8 && s_feed < FEED_PING) {
        s_feed = (feed_t)(s_feed + 1);
        poor = 0;
        ESP_LOGW(TAG, "few readings, trying way %d", (int)s_feed);
    }
}

/* A different router or channel looks like a different room */
static void follow_ap(void)
{
    uint8_t b[6], ch;
    if (!net_ap(b, &ch, NULL)) return;
    if (memcmp(b, s_bssid, 6) != 0) memcpy(s_bssid, b, 6);
    LOCK();
    bool known = g_cfg.cal_ok && g_cfg.cal_channel == ch && memcmp(g_cfg.cal_bssid, b, 6) == 0;
    if (!known && !S.calibrating) {
        S.calibrating = true;
        S.cal_pct = 0;
        s_cal_running = false;
        s_cal_at = esp_timer_get_time() + 5000000;
    }
    UNLOCK();
}

static void start_event(uint32_t start) { tg_notify(N_MOTION, start, 0, 0); }

static void finish_calibration(void)
{
    motion_baseline_t b;
    motion_level_baseline_t l;
    motion_cal_result_t r = motion_cal_end(&s_cal, &b, &l);
    s_cal_running = false;
    if (r == CAL_NO_DATA) { /* the router was silent: try again */
        s_cal_at = esp_timer_get_time() + 10000000;
        return;
    }
    uint8_t mac[6], ch;
    if (!net_ap(mac, &ch, NULL)) { s_cal_at = esp_timer_get_time() + 10000000; return; }
    LOCK();
    g_cfg.cal = b;
    g_cfg.cal_level = l;
    g_cfg.cal_ok = 1;
    g_cfg.cal_channel = ch;
    memcpy(g_cfg.cal_bssid, mac, 6);
    motion_detector_init(&s_det, b, l, g_cfg.sensitivity);
    S.calibrating = false;
    S.cal_pct = 100;
    S.cal_noisy = r == CAL_NOISY;
    UNLOCK();
    ESP_LOGI(TAG, "calibrated: base %.4f sigma %.4f, strength %d base %.4f%s", b.base, b.sigma, l.which, l.which < 0 ? 0.f : l.b.base, r == CAL_NOISY ? ", noisy" : "");
    cfg_save();
    tg_notify(N_CALIBRATED, r == CAL_NOISY, 0, 0);
}

/* What the receiver amplified a packet by, in dB against its usual gain. False while the usual gain is being learned. */
static bool gain_of(const reading_t *r, float *db)
{
    static int learned; /* packets looked at, -1 = known */
    static bool works;
    *db = 0;
    if (learned >= 0) {
        uint8_t a;
        int8_t f;
        esp_csi_gain_ctrl_record_rx_gain(r->agc, r->fft);
        works = esp_csi_gain_ctrl_get_rx_gain_baseline(&a, &f) == ESP_OK;
        if (!works && ++learned < 300) return false;
        learned = -1; /* without it the RSSI has to do */
    }
    float k = 1.f;
    if (works && esp_csi_gain_ctrl_get_gain_compensation(&k, r->agc, r->fft) == ESP_OK && k > 0.001f && k < 1000.f) *db = -20.f * log10f(k);
    return true;
}

static void take(const reading_t *r)
{
    float db, level[MOTION_LEVELS];
    if (!gain_of(r, &db)) return;
    motion_levels(&s_lev, r->iq, r->len, r->skip, db, r->rssi, r->rate, level);
    motion_window_add(&s_win, r->iq, r->len, r->skip, level);
    body_add(&s_body, r->iq, r->len, r->skip, r->ms, level);
}

static void start_over(void)
{
    motion_window_reset(&s_win);
    body_reset(&s_body);
    memset(&s_lev, 0, sizeof(s_lev));
}

static sense_debug_t s_dbg;
void sense_debug(sense_debug_t *out) { LOCK(); *out = s_dbg; UNLOCK(); }

static void sense_task(void *arg)
{
    (void)arg;
    reading_t r;
    uint16_t kinds[16] = {0};
    uint8_t kind = 0xFF;
    int got = 0, second = 0, silent_s = 0;
    bool told_blind = false, told_stuck = false, alerted = false;
    int64_t motion_us = 0;
    uint32_t motion_at = 0;
    bool motion_armed = false;
    int64_t last = esp_timer_get_time();

    csi_on();
    for (;;) {
        int64_t until = last + EVAL_MS * 1000;
        for (;;) {
            int64_t left = until - esp_timer_get_time();
            if (left <= 0) break;
            if (xQueueReceive(s_q, &r, pdMS_TO_TICKS(left / 1000 + 1)) != pdTRUE) continue;
            got++;
            kinds[r.cls & 15]++;
            if (kind == 0xFF) kind = r.cls & 15;
            if ((r.cls & 15) == kind) take(&r);
        }
        int64_t now = esp_timer_get_time();
        int dt = (int)((now - last) / 1000);
        last = now;

        if (++second == 4) {
            second = 0;
            /* Stay with the most common kind of packet; mixing them would look like motion */
            int best = 0;
            for (int i = 1; i < 16; i++) if (kinds[i] > kinds[best]) best = i;
            if (kinds[best] > 0 && best != kind && kinds[best] > 2 * kinds[kind & 15]) {
                kind = (uint8_t)best;
                start_over();
            }
            memset(kinds, 0, sizeof(kinds));
            LOCK();
            S.pps = got;
            static uint32_t r0, a0, o0;
            uint32_t r1 = s_n.router, a1 = s_n.ack, o1 = s_n.other;
            s_frames = (frames_t){.router = (int)(r1 - r0), .ack = (int)(a1 - a0), .other = (int)(o1 - o0), .feed = (int)s_feed};
            r0 = r1; a0 = a1; o0 = o1;
            UNLOCK();
            feed_judge(got);
            silent_s = got < 5 ? silent_s + 1 : 0;
            if (silent_s >= 5 && s_other > 20) s_any = true;
            s_other = 0;
            if (silent_s == 3) start_over();
            got = 0;
            ping_follow();
            follow_ap();
            history_flush(false);
        }

        if (now - s_asked < 5000000 && s_asked) {
            float amp[MOTION_TONES], dev[MOTION_TONES];
            if (silent_s < 3 && motion_window_spectrum(&s_win, amp, dev)) {
                LOCK();
                spectrum_row_t *row = &s_rows[s_row_n % SPECTRUM_ROWS];
                row->tick = S.ticks + 1;
                for (int i = 0; i < MOTION_TONES; i++) {
                    float a = amp[i] * 80.f, d = dev[i] * 1000.f;
                    row->amp[i] = a > 255 ? 255 : (uint8_t)a;
                    row->dev[i] = d > 255 ? 255 : (uint8_t)d;
                }
                memcpy(row->fast, s_body.s.spectrum, sizeof(row->fast));
                s_row_n++;
                UNLOCK();
            }
        }

        float score = silent_s >= 3 ? -1.f : motion_window_score(&s_win), level[MOTION_LEVELS];
        motion_window_levels(&s_win, level);

        if (S.calibrating) {
            if (!s_cal_running && now >= s_cal_at) {
                motion_cal_begin(&s_cal);
                s_cal_running = true;
            } else if (s_cal_running) {
                motion_cal_add(&s_cal, score, level);
                LOCK();
                S.cal_pct = s_cal.n * 100 / CAL_EVALS;
                UNLOCK();
                if (s_cal.n >= CAL_EVALS) finish_calibration();
                else if (silent_s > 20) { s_cal_running = false; s_cal_at = now + 10000000; }
            }
        }

        LOCK();
        bool ready = g_cfg.cal_ok && !S.calibrating && score >= 0;
        bool was = S.motion;
        bool moving = ready ? motion_detector_step(&s_det, score, level, dt) : (was && !S.calibrating && silent_s < 10);
        bool guard = S.armed && (s_arm_at == 0 || now >= s_arm_at);
        if (guard && s_arm_at) { s_arm_at = 0; board_play(SND_ARMED); }
        if (s_snooze_until && now >= s_snooze_until) s_snooze_until = 0;
        bool quiet = s_snooze_until != 0;
        bool learning = S.calibrating && s_cal_running;
        const body_state_t *body = body_step(&s_body, (uint32_t)(now / 1000), ready && moving, learning || (ready && s_det.level < 25));
        S.activity = ready ? body->activity : ACT_NOBODY;
        S.breaths = ready ? body->breaths : 0;
        S.echo = (int)(fminf(body->echo, 2.f) * 1000.f);
        S.speed = (int)(body->speed * 100.f);
        s_dbg = (sense_debug_t){.score = score, .base = s_det.b.base, .limit = motion_threshold(&s_det), .level = {level[0], level[1]}, .level_base = s_det.lb.b.base,
            .which = s_det.lb.which, .quiet = s_body.calm_var, .level_quiet = {s_body.level_var[0], s_body.level_var[1]},
            .speed_now = s_body.speeds[(s_body.speed_at + 11) % 12], .calm_n = s_body.calm_n};
        S.sensing = ready;
        S.motion = moving;
        S.level = ready ? s_det.level : 0;
        S.ticks++;
        memmove(S.trace, S.trace + 1, TRACE_LEN - 1);
        S.trace[TRACE_LEN - 1] = (uint8_t)S.level;
        if (moving && !was) { motion_us = now; motion_at = (uint32_t)time(NULL); S.peak = 0; motion_armed = false; alerted = false; told_stuck = false; }
        if (moving && S.level > S.peak) S.peak = S.level;
        if (moving && guard) motion_armed = true;
        int secs = moving || was ? (int)((now - motion_us) / 1000000) : 0;
        S.motion_s = moving ? secs : 0;
        int peak = S.peak;
        S.arm_in = S.armed && s_arm_at ? (int)((s_arm_at - now) / 1000000) + 1 : 0;
        S.snooze = s_snooze_until ? (int)((s_snooze_until - now) / 1000000) + 1 : 0;
        UNLOCK();

        if (moving && guard && !quiet && !alerted) {
            alerted = true;
            board_play(SND_MOTION);
            start_event(motion_at);
        }
        if (moving && !told_stuck && secs >= STUCK_AFTER_S) {
            told_stuck = true;
            tg_notify(N_STUCK, (uint32_t)secs, 0, 0);
        }
        if (was && !moving) {
            /* The detector waits four quiet seconds before it says "over"; they are not part of the motion */
            int real = secs > 5 ? secs - 4 : 1;
            if (motion_at > 1700000000) history_add(motion_at, (uint32_t)real, (uint8_t)peak, motion_armed);
            if (alerted) tg_notify(N_MOTION_END, motion_at, (uint32_t)real, (uint32_t)peak);
        }
        if (guard && net_online() && silent_s >= BLIND_AFTER_S && !told_blind) { told_blind = true; tg_notify(N_BLIND, 0, 0, 0); }
        if (told_blind && silent_s == 0) { told_blind = false; tg_notify(N_SEEING, 0, 0, 0); }
    }
}

void sense_start(void)
{
    s_lock = xSemaphoreCreateMutex();
    s_q = xQueueCreate(24, sizeof(reading_t));
    motion_window_reset(&s_win);
    S.armed = g_cfg.armed;
    if (g_cfg.cal_ok) motion_detector_init(&s_det, g_cfg.cal, g_cfg.cal_level, g_cfg.sensitivity);
    xTaskCreate(sense_task, "sense", 8192, NULL, 6, NULL);
    xTaskCreate(feed_task, "feed", 3072, NULL, 4, NULL);
}

void sense_get(sense_state_t *out)
{
    if (s_lock == NULL) { memset(out, 0, sizeof(*out)); return; }
    LOCK();
    *out = S;
    UNLOCK();
}

int sense_spectrum(uint32_t since, spectrum_row_t out[SPECTRUM_ROWS])
{
    s_asked = esp_timer_get_time();
    int n = 0;
    LOCK();
    for (int i = s_row_n > SPECTRUM_ROWS ? s_row_n - SPECTRUM_ROWS : 0; i < s_row_n; i++) {
        const spectrum_row_t *r = &s_rows[i % SPECTRUM_ROWS];
        if (r->tick > since) out[n++] = *r;
    }
    UNLOCK();
    return n;
}

void sense_frames(frames_t *out)
{
    LOCK();
    *out = s_frames;
    UNLOCK();
}

int sense_rssi(void) { return esp_timer_get_time() - s_rssi_at > 2000000 ? 0 : s_rssi16 / 16; }

void sense_arm(int delay_s)
{
    LOCK();
    S.armed = true;
    s_snooze_until = 0;
    s_arm_at = delay_s > 0 ? esp_timer_get_time() + (int64_t)delay_s * 1000000 : 0;
    S.arm_in = delay_s > 0 ? delay_s : 0;
    S.snooze = 0;
    g_cfg.armed = 1;
    UNLOCK();
    cfg_save();
    if (delay_s <= 0) board_play(SND_ARMED);
}

void sense_disarm(void)
{
    LOCK();
    S.armed = false;
    S.arm_in = S.snooze = 0;
    s_arm_at = s_snooze_until = 0;
    g_cfg.armed = 0;
    UNLOCK();
    cfg_save();
    board_play(SND_DISARMED);
}

void sense_snooze(int seconds)
{
    LOCK();
    s_snooze_until = seconds > 0 ? esp_timer_get_time() + (int64_t)seconds * 1000000 : 0;
    S.snooze = seconds > 0 ? seconds : 0;
    UNLOCK();
}

void sense_set_sensitivity(int v)
{
    if (v < 1) v = 1;
    if (v > 10) v = 10;
    LOCK();
    g_cfg.sensitivity = (uint8_t)v;
    s_det.sensitivity = v;
    UNLOCK();
    cfg_save();
}

void sense_calibrate(int delay_s)
{
    LOCK();
    S.calibrating = true;
    S.cal_pct = 0;
    s_cal_running = false;
    s_cal_at = esp_timer_get_time() + (int64_t)delay_s * 1000000;
    UNLOCK();
}
