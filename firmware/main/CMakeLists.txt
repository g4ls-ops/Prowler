idf_component_register(
    SRCS "main.c" "cfg.c" "board.c" "net.c" "history.c" "sense.c" "tg.c" "api.c" "usb.c"
    INCLUDE_DIRS "."
    REQUIRES motion nvs_flash esp_wifi esp_netif esp_event esp_timer esp_http_client esp_http_server
             mbedtls esp-tls json lwip esp_app_format esp_system
             esp_driver_gpio esp_driver_ledc esp_driver_usb_serial_jtag
)
