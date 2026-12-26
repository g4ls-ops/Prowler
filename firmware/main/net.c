#include "net.h"

#include <stdio.h>
#include <string.h>

#include "cfg.h"
#include "esp_event.h"
#include "esp_log.h"
#include "esp_mac.h"
#include "esp_netif.h"
#include "esp_netif_sntp.h"
#include "esp_timer.h"
#include "esp_wifi.h"
#include "freertos/FreeRTOS.h"
#include "mdns.h"

static const char *TAG = "net";
static esp_netif_t *s_if;
static volatile bool s_online;
static volatile uint32_t s_gw;
static char s_id[8];
static char s_ip[16];
static const char *volatile s_err = "";
static int64_t s_lost_us;
static volatile uint32_t s_outage;
static esp_timer_handle_t s_retry;
static int s_tries;

static void retry_cb(void *arg) { (void)arg; if (g_cfg.ssid[0]) esp_wifi_connect(); }

static void on_event(void *arg, esp_event_base_t base, int32_t id, void *data)
{
    (void)arg;
    if (base == WIFI_EVENT && id == WIFI_EVENT_STA_START) {
        if (g_cfg.ssid[0]) esp_wifi_connect();
    } else if (base == WIFI_EVENT && id == WIFI_EVENT_STA_DISCONNECTED) {
        const wifi_event_sta_disconnected_t *e = data;
        if (s_online) s_lost_us = esp_timer_get_time();
        s_online = false;
        switch (e->reason) {
        case WIFI_REASON_NO_AP_FOUND: s_err = "network not found"; break;
        case WIFI_REASON_AUTH_FAIL:
        case WIFI_REASON_4WAY_HANDSHAKE_TIMEOUT:
        case WIFI_REASON_HANDSHAKE_TIMEOUT: s_err = "wrong password"; break;
        default: s_err = "connection lost"; break;
        }
        ESP_LOGW(TAG, "disconnected, reason %d", e->reason);
        int wait_s = s_tries < 5 ? 1 : s_tries < 20 ? 5 : 30;
        s_tries++;
        esp_timer_stop(s_retry);
        esp_timer_start_once(s_retry, (uint64_t)wait_s * 1000000ULL);
    } else if (base == IP_EVENT && id == IP_EVENT_STA_GOT_IP) {
        const ip_event_got_ip_t *e = data;
        s_gw = e->ip_info.gw.addr;
        snprintf(s_ip, sizeof(s_ip), IPSTR, IP2STR(&e->ip_info.ip));
        if (s_lost_us) s_outage = (uint32_t)((esp_timer_get_time() - s_lost_us) / 1000000);
        s_lost_us = 0;
        s_tries = 0;
        s_err = "";
        s_online = true;
    }
}

static void apply(void)
{
    wifi_config_t c = {0};
    memcpy(c.sta.ssid, g_cfg.ssid, strnlen(g_cfg.ssid, 32));
    memcpy(c.sta.password, g_cfg.pass, strnlen(g_cfg.pass, 64));
    c.sta.scan_method = WIFI_ALL_CHANNEL_SCAN;
    c.sta.sort_method = WIFI_CONNECT_AP_BY_SIGNAL;
    c.sta.pmf_cfg.capable = true;
    c.sta.sae_pwe_h2e = WPA3_SAE_PWE_BOTH;
    ESP_ERROR_CHECK_WITHOUT_ABORT(esp_wifi_set_config(WIFI_IF_STA, &c));
}

void net_start(void)
{
    ESP_ERROR_CHECK(esp_netif_init());
    ESP_ERROR_CHECK(esp_event_loop_create_default());
    s_if = esp_netif_create_default_wifi_sta();
    uint8_t mac[6];
    esp_read_mac(mac, ESP_MAC_WIFI_STA);
    snprintf(s_id, sizeof(s_id), "%02X%02X", mac[4], mac[5]);
    char host[24];
    snprintf(host, sizeof(host), "prowler-%s", s_id);
    esp_netif_set_hostname(s_if, host);

    esp_timer_create_args_t ta = {.callback = retry_cb, .name = "wifi_retry"};
    ESP_ERROR_CHECK(esp_timer_create(&ta, &s_retry));
    wifi_init_config_t init = WIFI_INIT_CONFIG_DEFAULT();
    init.nvs_enable = 0; /* the settings are ours to keep */
    ESP_ERROR_CHECK(esp_wifi_init(&init));
    ESP_ERROR_CHECK(esp_event_handler_register(WIFI_EVENT, ESP_EVENT_ANY_ID, on_event, NULL));
    ESP_ERROR_CHECK(esp_event_handler_register(IP_EVENT, IP_EVENT_STA_GOT_IP, on_event, NULL));
    ESP_ERROR_CHECK(esp_wifi_set_storage(WIFI_STORAGE_RAM));
    ESP_ERROR_CHECK(esp_wifi_set_mode(WIFI_MODE_STA));
    apply();
    ESP_ERROR_CHECK(esp_wifi_start());
#if CONFIG_IDF_TARGET_ESP32C5
    /* The detector is tuned for 2.4 GHz */
    ESP_ERROR_CHECK_WITHOUT_ABORT(esp_wifi_set_band_mode(WIFI_BAND_MODE_2G_ONLY));
#endif
    ESP_ERROR_CHECK(esp_wifi_set_bandwidth(WIFI_IF_STA, WIFI_BW_HT20));
    ESP_ERROR_CHECK(esp_wifi_set_ps(WIFI_PS_NONE)); /* sleeping would drop readings */

    esp_sntp_config_t sntp = ESP_NETIF_SNTP_DEFAULT_CONFIG("pool.ntp.org");
    esp_netif_sntp_init(&sntp);

    if (mdns_init() == ESP_OK) {
        mdns_hostname_set(host);
        mdns_instance_name_set("Prowler");
        mdns_txt_item_t txt[] = {{"id", s_id}};
        mdns_service_add(host, "_prowler", "_tcp", 80, txt, 1);
    }
}

void net_reconnect(void)
{
    s_tries = 0;
    s_err = "";
    esp_timer_stop(s_retry);
    esp_wifi_disconnect();
    apply();
    esp_timer_start_once(s_retry, 500000);
}

bool net_online(void) { return s_online; }
uint32_t net_gateway(void) { return s_gw; }
const char *net_id(void) { return s_id; }
const char *net_error(void) { return s_err; }
void net_ip(char out[16]) { strlcpy(out, s_online ? s_ip : "", 16); }

uint32_t net_take_outage(void)
{
    uint32_t v = s_outage;
    s_outage = 0;
    return v;
}

bool net_ap(uint8_t bssid[6], uint8_t *channel, int8_t *rssi)
{
    wifi_ap_record_t ap;
    if (!s_online || esp_wifi_sta_get_ap_info(&ap) != ESP_OK) return false;
    if (bssid) memcpy(bssid, ap.bssid, 6);
    if (channel) *channel = ap.primary;
    if (rssi) *rssi = ap.rssi;
    return true;
}
