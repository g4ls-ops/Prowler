#include "board.h"

#include <stdint.h>

#include "cfg.h"
#include "driver/gpio.h"
#include "driver/ledc.h"
#include "esp_timer.h"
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

static volatile int64_t s_track_until;

int board_tracking(void)
{
    int64_t left = s_track_until - esp_timer_get_time();
    return left > 0 ? (int)(left / 1000000) + 1 : 0;
}

void board_track(int seconds)
{
    if (seconds > 600) seconds = 600;
    s_track_until = seconds > 0 && board_has_buzzer() ? esp_timer_get_time() + (int64_t)seconds * 1000000 : 0;
}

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

static int between(int v, int lo, int hi, int at_lo, int at_hi)
{
    if (v < lo) v = lo;
    if (v > hi) v = hi;
    return at_lo + (at_hi - at_lo) * (v - lo) / (hi - lo);
}

/* What to beep between the melodies: pause in milliseconds and pitch. A pause of 0 means silence. */
static int beat(uint16_t *hz)
{
    if (board_tracking()) {
        int rssi = sense_rssi();
        if (rssi == 0) return 0;
        *hz = (uint16_t)between(rssi, -85, -30, 2300, 3700);
        return between(rssi, -85, -30, 1300, 70);
    }
    sense_state_t s;
    sense_get(&s);
    /* While the guard is on, the first 20 seconds of a movement beep faster the stronger it is */
    if (g_cfg.sound && s.motion && s.armed && !s.arm_in && !s.snooze && s.motion_s < 20 && s.level > 0) {
        *hz = 3000;
        return between(s.level, 30, 100, 900, 110);
    }
    return 0;
}

static void buzzer_task(void *arg)
{
    (void)arg;
    sound_t s;
    for (;;) {
        uint16_t hz = 0;
        int pause = beat(&hz);
        if (pause) { tone(hz); vTaskDelay(pdMS_TO_TICKS(35)); tone(0); }
        if (xQueueReceive(s_q, &s, pdMS_TO_TICKS(pause ? pause : 200)) != pdTRUE) continue;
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
    xTaskCreate(buzzer_task, "buzzer", 3072, NULL, 2, NULL);
#else
    (void)SOUNDS;
#endif
    xTaskCreate(board_task, "board", 4096, NULL, 3, NULL);
}
