/* Prowler: a motion sensor made of Wi-Fi. (c) 2026 g4ls corp */
#include "api.h"
#include "board.h"
#include "cfg.h"
#include "esp_err.h"
#include "history.h"
#include "net.h"
#include "nvs_flash.h"
#include "sense.h"
#include "tg.h"
#include "usb.h"

void app_main(void)
{
    esp_err_t err = nvs_flash_init();
    if (err == ESP_ERR_NVS_NO_FREE_PAGES || err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        ESP_ERROR_CHECK(nvs_flash_erase());
        err = nvs_flash_init();
    }
    ESP_ERROR_CHECK(err);
    cfg_load();
    history_start();
    board_start();
    net_start();
    cfg_make_secrets();
    tg_start();
    sense_start();
    api_start();
    usb_start();
    board_play(SND_BOOT);
}
