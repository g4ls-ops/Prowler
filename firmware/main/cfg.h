/* Settings, kept in flash. */
#pragma once
#include <stdbool.h>
#include <stdint.h>
#include "motion.h"

typedef struct {
    char ssid[33];
    char pass[65];
    char token[80];     /* Telegram bot token, empty = no bot */
    char bot[40];       /* its username, learned from Telegram */
    int64_t owner;      /* the only chat that may use the bot, 0 = not paired yet */
    char code[8];       /* six digits that pair the owner */
    char key[20];       /* secret shared with the phone app, read over USB only */
    int32_t tz_min;     /* minutes east of UTC */
    uint8_t sensitivity;
    uint8_t sound;
    uint8_t summary;    /* daily summary at 21:00 */
    uint8_t armed;
    uint8_t cal_ok;
    uint8_t cal_channel;
    uint8_t cal_bssid[6];
    motion_baseline_t cal;
    motion_level_baseline_t cal_level;
} cfg_t;

extern cfg_t g_cfg;

void cfg_load(void);
void cfg_save(void);
/** Makes the app key and the pairing code if there are none. Call once Wi-Fi runs: the random numbers need the radio. */
void cfg_make_secrets(void);
void cfg_new_code(void);
void cfg_apply_tz(void);
void cfg_factory_reset(void);
