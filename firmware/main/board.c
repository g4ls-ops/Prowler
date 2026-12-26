#include "board.h"

#include <stdint.h>

#include "cfg.h"
#include "driver/gpio.h"
#include "driver/ledc.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/task.h"
#include "net.h"
#include "sdkconfig.h"
#include "sense.h"

typedef struct { uint16_t hz, ms; } note_t;
static const note_t BOOT[] = {{2900, 35}, {0, 0}};
static const note_t ARMED[] = {{2400, 60}, {0, 30}, {3200, 90}, {0, 0}};
static const note_t DISARMED[] = {{3200, 60}, {0, 30}, {2400, 90}, {0, 0}};
static const note_t MOTION[] = {{3000, 90}, {0, 60}, {3000, 90}, {0, 0}};
static const note_t FIND[] = {{3000, 120}, {0, 80}, {3000, 120}, {0, 80}, {3000, 120}, {0, 400}, {3000, 120}, {0, 80}, {3000, 120}, {0, 0}};
static const note_t RESET[] = {{2200, 600}, {0, 0}};
static const note_t *const SOUNDS[] = {BOOT, ARMED, DISARMED, MOTION, FIND, RESET};
static QueueHandle_t s_q;

bool board_has_buzzer(void) { return CONFIG_PROWLER_BUZZER_GPIO >= 0; }

void board_play(sound_t s)
{
    if (s_q == NULL || (!g_cfg.sound && s != SND_FIND && s != SND_RESET)) return;
    xQueueSend(s_q, &s, 0);
}

#if CONFIG_PROWLER_BUZZER_GPIO >= 0
static void tone(uint16_t hz)
{
    if (hz) ledc_set_freq(LEDC_LOW_SPEED_MODE, LEDC_TIMER_1, hz);
    ledc_set_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_1, hz ? 128 : 0);
    ledc_update_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_1);
}

static void buzzer_task(void *arg)
{
    (void)arg;
    sound_t s;
    for (;;) {
        if (xQueueReceive(s_q, &s, portMAX_DELAY) != pdTRUE) continue;
        for (const note_t *n = SOUNDS[s]; n->ms; n++) { tone(n->hz); vTaskDelay(pdMS_TO_TICKS(n->ms)); }
        tone(0);
    }
}
#endif

static void led(bool on) { gpio_set_level(CONFIG_PROWLER_LED_GPIO, on ? 0 : 1); } /* lit when low */

/* LED: fast blink = not set up or no Wi-Fi, solid = calibrating or motion, short blip = watching. Hold BOOT 10 s = factory reset. */
static void board_task(void *arg)
{
    (void)arg;
    uint32_t t = 0, held = 0;
    bool released = false;
    for (;;) {
        bool down = gpio_get_level(CONFIG_PROWLER_BUTTON_GPIO) == 0;
        if (!down) { released = true; held = 0; }
        if (down && released) held += 50;
        if (held == 10000) {
            board_play(SND_RESET);
            vTaskDelay(pdMS_TO_TICKS(800));
            cfg_factory_reset();
        }
        sense_state_t s;
        sense_get(&s);
        bool on;
        if (held > 3000) on = (t / 50) % 2;
        else if (!net_online()) on = (t / 125) % 2;
        else if (s.calibrating || s.motion) on = true;
        else on = t % (s.armed ? 1500 : 4000) < 60;
        led(on);
        t += 50;
        vTaskDelay(pdMS_TO_TICKS(50));
    }
}

void board_start(void)
{
    gpio_reset_pin(CONFIG_PROWLER_LED_GPIO);
    gpio_set_direction(CONFIG_PROWLER_LED_GPIO, GPIO_MODE_OUTPUT);
    led(false);
    gpio_config_t btn = {.pin_bit_mask = 1ULL << CONFIG_PROWLER_BUTTON_GPIO, .mode = GPIO_MODE_INPUT, .pull_up_en = GPIO_PULLUP_ENABLE};
    ESP_ERROR_CHECK(gpio_config(&btn));
#if CONFIG_PROWLER_BUZZER_GPIO >= 0
    /* Hold the pin low first: on the OUI-SPY it is a strapping pin and would hum */
    gpio_reset_pin(CONFIG_PROWLER_BUZZER_GPIO);
    gpio_set_direction(CONFIG_PROWLER_BUZZER_GPIO, GPIO_MODE_OUTPUT);
    gpio_set_level(CONFIG_PROWLER_BUZZER_GPIO, 0);
    ledc_timer_config_t tm = {.speed_mode = LEDC_LOW_SPEED_MODE, .duty_resolution = LEDC_TIMER_8_BIT, .timer_num = LEDC_TIMER_1, .freq_hz = 3000, .clk_cfg = LEDC_AUTO_CLK};
    ESP_ERROR_CHECK(ledc_timer_config(&tm));
    ledc_channel_config_t ch = {.gpio_num = CONFIG_PROWLER_BUZZER_GPIO, .speed_mode = LEDC_LOW_SPEED_MODE, .channel = LEDC_CHANNEL_1, .timer_sel = LEDC_TIMER_1, .duty = 0};
    ESP_ERROR_CHECK(ledc_channel_config(&ch));
    s_q = xQueueCreate(6, sizeof(sound_t));
    xTaskCreate(buzzer_task, "buzzer", 2560, NULL, 2, NULL);
#else
    (void)SOUNDS;
#endif
    xTaskCreate(board_task, "board", 4096, NULL, 3, NULL);
}
