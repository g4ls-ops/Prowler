#include "usb.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "api.h"
#include "cJSON.h"
#include "cfg.h"
#include "driver/usb_serial_jtag.h"
#include "driver/usb_serial_jtag_vfs.h"
#include "esp_app_desc.h"
#include "esp_system.h"
#include "esp_wifi.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "net.h"
#include "sense.h"
#include "sdkconfig.h"
#include "tg.h"

/* Answers start with "@P ", so the page can tell them from log lines */
static void reply(cJSON *j)
{
    char *s = cJSON_PrintUnformatted(j);
    cJSON_Delete(j);
    if (s) { printf("\n@P %s\n", s); fflush(stdout); free(s); }
}

static void copy(const cJSON *j, const char *k, char *out, size_t cap)
{
    const char *v = cJSON_GetStringValue(cJSON_GetObjectItem(j, k));
    if (v) strlcpy(out, v, cap);
}

static void hello(void)
{
    cJSON *j = cJSON_CreateObject();
    cJSON_AddStringToObject(j, "type", "hello");
    cJSON_AddStringToObject(j, "id", net_id());
    cJSON_AddStringToObject(j, "chip", CONFIG_IDF_TARGET);
    cJSON_AddStringToObject(j, "version", esp_app_get_description()->version);
    cJSON_AddStringToObject(j, "ssid", g_cfg.ssid);
    cJSON_AddBoolToObject(j, "token", g_cfg.token[0] != 0);
    /* Read over the cable only: whoever holds the board may pair a phone */
    cJSON_AddStringToObject(j, "key", g_cfg.key);
    cJSON_AddStringToObject(j, "code", g_cfg.owner ? "" : g_cfg.code);
    cJSON_AddStringToObject(j, "error", net_error());
    cJSON_AddNumberToObject(j, "requests", api_requests());
    frames_t f;
    sense_frames(&f);
    cJSON *k = cJSON_AddObjectToObject(j, "frames");
    cJSON_AddNumberToObject(k, "router", f.router);
    cJSON_AddNumberToObject(k, "ack", f.ack);
    cJSON_AddNumberToObject(k, "other", f.other);
    cJSON_AddNumberToObject(k, "feed", f.feed);
    cJSON_AddItemToObject(j, "status", api_status());
    reply(j);
}

static void scan(void)
{
    wifi_scan_config_t sc = {0};
    cJSON *j = cJSON_CreateObject();
    cJSON_AddStringToObject(j, "type", "scan");
    cJSON *a = cJSON_AddArrayToObject(j, "networks");
    /* A pending connection attempt would block the scan */
    if (!net_online()) esp_wifi_disconnect();
    if (esp_wifi_scan_start(&sc, true) == ESP_OK) {
        uint16_t n = 20;
        wifi_ap_record_t *ap = calloc(n, sizeof(*ap));
        if (ap && esp_wifi_scan_get_ap_records(&n, ap) == ESP_OK) {
            for (int i = 0; i < n; i++) {
                if (ap[i].ssid[0] == 0) continue;
                cJSON *o = cJSON_CreateObject();
                cJSON_AddStringToObject(o, "ssid", (const char *)ap[i].ssid);
                cJSON_AddNumberToObject(o, "rssi", ap[i].rssi);
                cJSON_AddBoolToObject(o, "open", ap[i].authmode == WIFI_AUTH_OPEN);
                cJSON_AddItemToArray(a, o);
            }
        }
        free(ap);
    }
    reply(j);
}

static void configure(const cJSON *j)
{
    char ssid[33], pass[65], token[80];
    strlcpy(ssid, g_cfg.ssid, sizeof(ssid));
    strlcpy(pass, g_cfg.pass, sizeof(pass));
    strlcpy(token, g_cfg.token, sizeof(token));
    copy(j, "ssid", ssid, sizeof(ssid));
    copy(j, "pass", pass, sizeof(pass));
    copy(j, "token", token, sizeof(token));
    bool wifi = strcmp(ssid, g_cfg.ssid) || strcmp(pass, g_cfg.pass), bot = strcmp(token, g_cfg.token);
    strlcpy(g_cfg.ssid, ssid, sizeof(g_cfg.ssid));
    strlcpy(g_cfg.pass, pass, sizeof(g_cfg.pass));
    const cJSON *tz = cJSON_GetObjectItem(j, "tz");
    if (cJSON_IsNumber(tz) && tz->valueint >= -840 && tz->valueint <= 840) { g_cfg.tz_min = tz->valueint; cfg_apply_tz(); }
    if (bot) {
        strlcpy(g_cfg.token, token, sizeof(g_cfg.token));
        g_cfg.bot[0] = 0;
        g_cfg.owner = 0;
        cfg_new_code();
    }
    cfg_save();
    if (bot) tg_restart();
    if (wifi || !net_online()) net_reconnect();
    hello();
}

static void line_in(const char *s)
{
    cJSON *j = cJSON_Parse(s);
    const char *cmd = cJSON_GetStringValue(cJSON_GetObjectItem(j, "cmd"));
    if (cmd == NULL) { cJSON_Delete(j); return; }
    if (!strcmp(cmd, "hello")) hello();
    else if (!strcmp(cmd, "scan")) scan();
    else if (!strcmp(cmd, "config")) configure(j);
    else if (!strcmp(cmd, "unpair")) { g_cfg.owner = 0; cfg_new_code(); cfg_save(); tg_restart(); hello(); }
    else if (!strcmp(cmd, "newkey")) { g_cfg.key[0] = 0; cfg_make_secrets(); hello(); }
    else if (!strcmp(cmd, "reset")) cfg_factory_reset();
    else if (api_command(cmd, j)) hello();
    cJSON_Delete(j);
}

static void usb_task(void *arg)
{
    (void)arg;
    static char line[600];
    size_t n = 0;
    for (;;) {
        char ch;
        if (usb_serial_jtag_read_bytes(&ch, 1, portMAX_DELAY) != 1) continue;
        if (ch == '\n' || ch == '\r') {
            line[n < sizeof(line) ? n : 0] = 0;
            if (n && n < sizeof(line)) line_in(line);
            n = 0;
        } else {
            if (n < sizeof(line) - 1) line[n] = ch;
            if (n < sizeof(line) + 1) n++; /* too long: ignored until the next line */
        }
    }
}

void usb_start(void)
{
    usb_serial_jtag_driver_config_t c = {.tx_buffer_size = 2048, .rx_buffer_size = 1024};
    ESP_ERROR_CHECK(usb_serial_jtag_driver_install(&c));
    usb_serial_jtag_vfs_use_driver();
    xTaskCreate(usb_task, "usb", 6144, NULL, 2, NULL);
}
