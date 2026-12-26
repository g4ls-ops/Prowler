/* The Telegram bot: alerts to the owner, and commands from the owner only. */
#pragma once
#include <stdbool.h>
#include <stdint.h>

typedef enum { N_MOTION, N_MOTION_END, N_STUCK, N_BLIND, N_SEEING, N_CALIBRATED, N_BACK } notice_t;
typedef enum { TG_OFF, TG_CONNECTING, TG_PAIRING, TG_ON, TG_REFUSED } tg_state_t;

void tg_start(void);
/** After the token changed. */
void tg_restart(void);
tg_state_t tg_state(void);
const char *tg_state_name(void);
/** Queues a message; never blocks. */
void tg_notify(notice_t what, uint32_t a, uint32_t b, uint32_t c);
