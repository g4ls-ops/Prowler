/* LED, BOOT button and buzzer. */
#pragma once
#include <stdbool.h>

typedef enum { SND_BOOT, SND_ARMED, SND_DISARMED, SND_MOTION, SND_FIND, SND_RESET } sound_t;

void board_start(void);
bool board_has_buzzer(void);
void board_play(sound_t s);
