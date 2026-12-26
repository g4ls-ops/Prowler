/* LED, BOOT button and buzzer. */
#pragma once
#include <stdbool.h>

typedef enum { SND_BOOT, SND_ARMED, SND_DISARMED, SND_MOTION, SND_FIND, SND_RESET } sound_t;

void board_start(void);
bool board_has_buzzer(void);
void board_play(sound_t s);
/** Beeps that get faster the stronger the router's signal is, like a metal detector. 0 seconds stops it. */
void board_track(int seconds);
int board_tracking(void); /* seconds left */
