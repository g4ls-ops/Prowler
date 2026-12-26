#include "history.h"

#include <string.h>

#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "nvs.h"
#include "nvs_flash.h"

typedef struct {
    uint32_t next_seq;
    uint32_t top_hour; /* hour number (epoch / 3600) that hours[top_hour % HIST_HOURS] stands for */
    uint16_t head, count;
    hist_event_t ev[HIST_EVENTS];
    uint16_t hours[HIST_HOURS];
} hist_t;

static hist_t H;
static hist_t s_copy; /* written to flash from here, outside the lock */
static SemaphoreHandle_t s_lock;
static bool s_dirty;
static int64_t s_saved_us;

#define LOCK() xSemaphoreTake(s_lock, portMAX_DELAY)
#define UNLOCK() xSemaphoreGive(s_lock)

bool history_clock_ok(void) { return time(NULL) > 1700000000; }

void history_start(void)
{
    s_lock = xSemaphoreCreateMutex();
    H.next_seq = 1;
    esp_err_t err = nvs_flash_init_partition("hist");
    if (err == ESP_ERR_NVS_NO_FREE_PAGES || err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        nvs_flash_erase_partition("hist");
        nvs_flash_init_partition("hist");
    }
    nvs_handle_t h;
    if (nvs_open_from_partition("hist", "hist", NVS_READONLY, &h) == ESP_OK) {
        size_t n = sizeof(H);
        if (nvs_get_blob(h, "all", &H, &n) != ESP_OK || n != sizeof(H) || H.head >= HIST_EVENTS || H.count > HIST_EVENTS) {
            memset(&H, 0, sizeof(H));
            H.next_seq = 1;
        }
        nvs_close(h);
    }
}

static void roll(uint32_t hour)
{
    if (H.top_hour == 0 || hour > H.top_hour + HIST_HOURS) memset(H.hours, 0, sizeof(H.hours));
    else for (uint32_t i = H.top_hour + 1; i <= hour; i++) H.hours[i % HIST_HOURS] = 0;
    if (hour > H.top_hour) H.top_hour = hour;
}

void history_add(uint32_t start, uint32_t secs, uint8_t peak, bool armed)
{
    if (secs == 0) secs = 1;
    LOCK();
    hist_event_t *e = &H.ev[H.head];
    e->seq = H.next_seq++;
    e->start = start;
    e->secs = secs > 65535 ? 65535 : (uint16_t)secs;
    e->peak = peak;
    e->flags = armed ? 1 : 0;
    H.head = (H.head + 1) % HIST_EVENTS;
    if (H.count < HIST_EVENTS) H.count++;
    /* Share the time over the hours it covers */
    roll((start + secs) / 3600);
    for (uint32_t t = start, end = start + secs; t < end;) {
        uint32_t hour = t / 3600, stop = (hour + 1) * 3600;
        if (stop > end) stop = end;
        if (hour + HIST_HOURS > H.top_hour) {
            uint32_t v = H.hours[hour % HIST_HOURS] + (stop - t);
            H.hours[hour % HIST_HOURS] = v > 3600 ? 3600 : (uint16_t)v;
        }
        t = stop;
    }
    s_dirty = true;
    UNLOCK();
}

int history_since(uint32_t since, hist_event_t *out, int max)
{
    int n = 0;
    LOCK();
    for (int i = 0; i < H.count && n < max; i++) {
        const hist_event_t *e = &H.ev[(H.head + HIST_EVENTS - H.count + i) % HIST_EVENTS];
        if (e->seq > since) out[n++] = *e;
    }
    UNLOCK();
    return n;
}

bool history_last(hist_event_t *out)
{
    LOCK();
    bool ok = H.count > 0;
    if (ok) *out = H.ev[(H.head + HIST_EVENTS - 1) % HIST_EVENTS];
    UNLOCK();
    return ok;
}

void history_hours(uint32_t now, uint16_t out[HIST_HOURS])
{
    uint32_t hour = now / 3600;
    LOCK();
    for (uint32_t i = 0; i < HIST_HOURS; i++) {
        uint32_t h = hour - i;
        out[i] = h <= H.top_hour && h + HIST_HOURS > H.top_hour ? H.hours[h % HIST_HOURS] : 0;
    }
    UNLOCK();
}

void history_day(uint32_t now, int days_ago, int *count, int *secs)
{
    time_t t = now;
    struct tm tm;
    localtime_r(&t, &tm);
    tm.tm_hour = tm.tm_min = tm.tm_sec = 0;
    uint32_t from = (uint32_t)mktime(&tm) - (uint32_t)days_ago * 86400u, to = from + 86400u;
    int c = 0, s = 0;
    LOCK();
    for (int i = 0; i < H.count; i++) {
        const hist_event_t *e = &H.ev[i];
        if (e->start >= from && e->start < to) { c++; s += e->secs; }
    }
    UNLOCK();
    *count = c;
    *secs = s;
}

void history_clear(void)
{
    LOCK();
    uint32_t keep = H.next_seq;
    memset(&H, 0, sizeof(H));
    H.next_seq = keep; /* numbers go on, so the phone never confuses old and new */
    s_dirty = true;
    s_saved_us = -60LL * 1000 * 1000; /* write it at the next chance */
    UNLOCK();
}

void history_flush(bool force)
{
    int64_t now = esp_timer_get_time();
    if (!s_dirty || (!force && now - s_saved_us < 60LL * 1000 * 1000)) return;
    LOCK();
    s_copy = H;
    s_dirty = false;
    s_saved_us = now;
    UNLOCK();
    nvs_handle_t h;
    if (nvs_open_from_partition("hist", "hist", NVS_READWRITE, &h) == ESP_OK) {
        nvs_set_blob(h, "all", &s_copy, sizeof(s_copy));
        nvs_commit(h);
        nvs_close(h);
    }
}
