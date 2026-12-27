/* The sensor: asks the router for readings, detects motion, keeps armed state. */
#pragma once
#include <stdbool.h>
#include <stdint.h>

#include "body.h"
#include "motion.h"

#define TRACE_LEN 40 /* levels of the last ten seconds */
#define ARM_DELAY_S 60

typedef struct {
    bool sensing;      /* readings arrive and the room is calibrated */
    bool calibrating;
    bool cal_noisy;    /* something moved during the last calibration */
    bool motion;
    bool armed;        /* on, or counting down */
    int arm_in;        /* seconds until the guard starts, 0 = it is on */
    int snooze;        /* seconds alerts stay quiet */
    int cal_pct;
    int level;         /* 0..100, 50 = motion */
    int peak;          /* highest level of the current motion */
    int pps;           /* readings per second */
    int motion_s;      /* how long the current motion lasts */
    activity_t activity;
    int breaths;       /* a minute, 0 = none found */
    int echo;          /* strength of the moving echo, thousandths of the signal */
    int speed;         /* cm/s, at least */
    uint32_t ticks;    /* evaluations since boot, four a second */
    uint8_t trace[TRACE_LEN]; /* oldest first */
} sense_state_t;

#define SPECTRUM_ROWS 12 /* three seconds */

typedef struct {
    uint32_t tick;
    uint8_t amp[MOTION_TONES]; /* strength, 80 = average */
    uint8_t dev[MOTION_TONES]; /* wobble, in thousandths of the average */
    uint8_t fast[BODY_BINS];   /* how fast the echo changes: 0.5 .. 16 Hz, 6 steps per dB over the quiet room */
} spectrum_row_t;

/* Packets with a reading in the last second, by kind, and how they are asked for: 0 = ACKs, 1 = DNS, 2 = pings. */
typedef struct { int router, ack, other, feed; } frames_t;
void sense_frames(frames_t *out);

/** Numbers behind the verdicts, for a debug log. */
typedef struct {
    float score, base, limit;          /* shape of the signal */
    float level[MOTION_LEVELS], level_base; /* its strength */
    int which;                         /* the level in use, -1 = none */
    float quiet, level_quiet[MOTION_LEVELS]; /* what the quiet room looks like to the speed estimate */
    float speed_now;                   /* m/s, one evaluation */
    int calm_n;
} sense_debug_t;
void sense_debug(sense_debug_t *out);

void sense_start(void);
/** Rows newer than `since`, oldest first. Rows are only made while somebody keeps asking. */
int sense_spectrum(uint32_t since, spectrum_row_t out[SPECTRUM_ROWS]);
void sense_get(sense_state_t *out);
/** Signal of the router right now in dBm, smoothed over a few packets. 0 = unknown. */
int sense_rssi(void);
void sense_arm(int delay_s);
void sense_disarm(void);
void sense_snooze(int seconds);
void sense_set_sensitivity(int v);
/** Waits delay_s so people can leave the room, then learns it for 30 seconds. */
void sense_calibrate(int delay_s);
