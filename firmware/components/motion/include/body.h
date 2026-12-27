/*
 * What the wobble of the signal says about the person who causes it: how strong the echo is, how fast its path
 * changes, and, in a quiet room, whether something breathes. Plain C like motion.h, tested in tests/host.
 *
 * All of this is an estimate from one link. The path to a body changes by up to two metres for every metre walked, and
 * by nothing when somebody walks along an ellipse around router and sensor, so the speed is a lower bound.
 */
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define BODY_TONES 26  /* neighbouring subcarriers in pairs, relative to their mean */
#define BODY_LEVELS 2  /* the levels of motion.h */
#define BODY_CH (BODY_TONES + BODY_LEVELS)
#define BODY_ROWS 112  /* readings kept for speed: two seconds at the usual rate */
#define BODY_SLOW 128  /* averages of 200 ms kept for breathing: 25.6 s */
#define BODY_BINS 32   /* 0.5 .. 16 Hz */

typedef enum { ACT_NOBODY = 0, ACT_STILL = 1, ACT_SMALL = 2, ACT_WALK = 3, ACT_FAST = 4 } activity_t;

typedef struct {
    activity_t activity;
    int breaths;  /* a minute, 0 = none found */
    float echo;   /* strength of the moving echo as a share of the whole signal */
    float speed;  /* m/s, at least */
    uint8_t spectrum[BODY_BINS]; /* power over the quiet room, 6 steps per dB, slowest first */
} body_state_t;

typedef struct {
    int16_t fast[BODY_ROWS][BODY_CH]; /* 4096 = average strength; levels: 4096 = a factor of e */
    uint32_t ms[BODY_ROWS];
    int head, count;
    int16_t slow[BODY_SLOW][BODY_CH];
    int slow_head, slow_count;
    int32_t sum[BODY_CH];
    int sum_n;
    uint32_t slot; /* number of the current 200 ms */
    float calm_var, calm[BODY_BINS]; /* the quiet room */
    float level_var[BODY_LEVELS], level_calm[BODY_LEVELS][BODY_BINS];
    int calm_n;
    float speeds[12]; /* three seconds */
    int speed_at, evals, fast_n;
    float found[5]; /* last breathing rates, 0 = none */
    int found_at;
    body_state_t s;
} body_t;

void body_reset(body_t *b);
/** Adds one CSI reading, as in motion_window_add, taken at `ms`. A level counts only as far as it was steady while the room was quiet. */
void body_add(body_t *b, const int8_t *iq, size_t len, size_t skip, uint32_t ms, const float level[BODY_LEVELS]);
/** Four times a second. moving = the detector's verdict, calm = far below its threshold. */
const body_state_t *body_step(body_t *b, uint32_t ms, bool moving, bool calm);
