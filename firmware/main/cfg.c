#include "cfg.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "esp_random.h"
#include "esp_system.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "nvs.h"
#include "nvs_flash.h"

cfg_t g_cfg;
static SemaphoreHandle_t s_lock;

static void get_str(nvs_handle_t h, const char *k, char *out, size_t cap)
{
    size_t n = cap;
    if (nvs_get_str(h, k, out, &n) != ESP_OK) out[0] = 0;
}

void cfg_load(void)
{
    s_lock = xSemaphoreCreateMutex();
    memset(&g_cfg, 0, sizeof(g_cfg));
    g_cfg.tz_min = 420;
    g_cfg.sensitivity = 5;
    g_cfg.sound = 1;
    g_cfg.summary = 1;
    nvs_handle_t h;
    if (nvs_open("prowler", NVS_READONLY, &h) != ESP_OK) { cfg_apply_tz(); return; }
    get_str(h, "ssid", g_cfg.ssid, sizeof(g_cfg.ssid));
    get_str(h, "pass", g_cfg.pass, sizeof(g_cfg.pass));
    get_str(h, "token", g_cfg.token, sizeof(g_cfg.token));
    get_str(h, "bot", g_cfg.bot, sizeof(g_cfg.bot));
    get_str(h, "code", g_cfg.code, sizeof(g_cfg.code));
    get_str(h, "key", g_cfg.key, sizeof(g_cfg.key));
    nvs_get_i64(h, "owner", &g_cfg.owner);
    nvs_get_i32(h, "tz", &g_cfg.tz_min);
    nvs_get_u8(h, "sens", &g_cfg.sensitivity);
    nvs_get_u8(h, "sound", &g_cfg.sound);
    nvs_get_u8(h, "summary", &g_cfg.summary);
    nvs_get_u8(h, "armed", &g_cfg.armed);
    size_t n = sizeof(g_cfg.cal);
    size_t m = sizeof(g_cfg.cal_bssid), l = sizeof(g_cfg.cal_level);
    if (nvs_get_blob(h, "cal", &g_cfg.cal, &n) == ESP_OK && n == sizeof(g_cfg.cal) &&
        nvs_get_blob(h, "cal2", &g_cfg.cal_level, &l) == ESP_OK && l == sizeof(g_cfg.cal_level) && /* missing after an update: learn the room again */
        nvs_get_blob(h, "calap", g_cfg.cal_bssid, &m) == ESP_OK && nvs_get_u8(h, "calch", &g_cfg.cal_channel) == ESP_OK) {
        g_cfg.cal_ok = 1;
    }
    nvs_close(h);
    cfg_apply_tz();
}

void cfg_save(void)
{
    xSemaphoreTake(s_lock, portMAX_DELAY);
    nvs_handle_t h;
    if (nvs_open("prowler", NVS_READWRITE, &h) == ESP_OK) {
        /* NVS skips values that did not change, so this does not wear the flash */
        nvs_set_str(h, "ssid", g_cfg.ssid);
        nvs_set_str(h, "pass", g_cfg.pass);
        nvs_set_str(h, "token", g_cfg.token);
        nvs_set_str(h, "bot", g_cfg.bot);
        nvs_set_str(h, "code", g_cfg.code);
        nvs_set_str(h, "key", g_cfg.key);
        nvs_set_i64(h, "owner", g_cfg.owner);
        nvs_set_i32(h, "tz", g_cfg.tz_min);
        nvs_set_u8(h, "sens", g_cfg.sensitivity);
        nvs_set_u8(h, "sound", g_cfg.sound);
        nvs_set_u8(h, "summary", g_cfg.summary);
        nvs_set_u8(h, "armed", g_cfg.armed);
        if (g_cfg.cal_ok) {
            nvs_set_blob(h, "cal", &g_cfg.cal, sizeof(g_cfg.cal));
            nvs_set_blob(h, "cal2", &g_cfg.cal_level, sizeof(g_cfg.cal_level));
            nvs_set_blob(h, "calap", g_cfg.cal_bssid, sizeof(g_cfg.cal_bssid));
            nvs_set_u8(h, "calch", g_cfg.cal_channel);
        }
        nvs_commit(h);
        nvs_close(h);
    }
    xSemaphoreGive(s_lock);
}

void cfg_new_code(void) { snprintf(g_cfg.code, sizeof(g_cfg.code), "%06u", (unsigned)(esp_random() % 1000000u)); }

void cfg_make_secrets(void)
{
    bool changed = false;
    if (g_cfg.key[0] == 0) {
        static const char ABC[] = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; /* 32 letters, without I, O, 0 and 1 */
        uint8_t r[16];
        esp_fill_random(r, sizeof(r));
        for (int i = 0; i < 16; i++) g_cfg.key[i] = ABC[r[i] & 31];
        g_cfg.key[16] = 0;
        changed = true;
    }
    if (g_cfg.code[0] == 0 && g_cfg.owner == 0) { cfg_new_code(); changed = true; }
    if (changed) cfg_save();
}

void cfg_apply_tz(void)
{
    char tz[24];
    int m = (int)g_cfg.tz_min;
    int a = abs(m);
    /* POSIX counts the other way round: UTC+7 is written as -7 */
    snprintf(tz, sizeof(tz), "UTC%c%02d:%02d", m >= 0 ? '-' : '+', (a / 60) % 24, a % 60);
    setenv("TZ", tz, 1);
    tzset();
}

void cfg_factory_reset(void)
{
    nvs_flash_erase();
    nvs_flash_erase_partition("hist");
    esp_restart();
}
