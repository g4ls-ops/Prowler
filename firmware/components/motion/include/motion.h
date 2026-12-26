/*
 * Motion detection from Wi-Fi channel state information (CSI).
 * Plain C with no ESP-IDF dependency, so tests/host can run it on a computer.
 *
 * A body that moves changes how the router's signal bounces around the room, so the strength of each
 * subcarrier wobbles. The score is how much they wobble over about a second; the detector compares it
 * with what the empty room looked like during calibration.
 */
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define MOTION_SC 64       /* subcarriers kept per reading */
#define MOTION_WIN 64      /* readings in the window */
#define MOTION_CAL_MAX 160 /* scores kept during calibration */
#define MOTION_TRIGGER 50  /* level at which motion starts */
#define MOTION_TONES 53    /* subcarriers -26..26, the ones that carry signal */

typedef struct {
    float ring[MOTION_WIN][MOTION_SC];
    float prev[2][MOTION_SC]; /* last two raw readings, for a median of three */
    int sc;                   /* subcarriers per reading, 0 before the first */
    int head, count, seen;
} motion_window_t;

typedef struct {
    float base;  /* typical score of the empty room */
    float sigma; /* how much that score varies */
} motion_baseline_t;

typedef struct {
    motion_baseline_t b;
    int sensitivity; /* 1 (dull) .. 10 (sharp) */
    bool active;
    int above;       /* recent evaluations over the threshold, as a bit history */
    int quiet_ms;
    int level;       /* 0..100, 50 = threshold */
} motion_detector_t;

typedef struct {
    float score[MOTION_CAL_MAX];
    int n;
} motion_cal_t;

typedef enum { CAL_OK = 0, CAL_NOISY = 1, CAL_NO_DATA = 2 } motion_cal_result_t;

void motion_window_reset(motion_window_t *w);
/** Adds one CSI reading: pairs of signed bytes (imaginary, real). skip = leading bytes that are not valid. */
bool motion_window_add(motion_window_t *w, const int8_t *iq, size_t len, size_t skip);
/** Wobble of the subcarriers over the window, or a negative number while there is too little data. */
float motion_window_score(const motion_window_t *w);

/** Strength and wobble of every subcarrier, lowest frequency first, 312.5 kHz apart around the channel's centre. False while there is too little data. */
bool motion_window_spectrum(const motion_window_t *w, float amp[MOTION_TONES], float dev[MOTION_TONES]);

void motion_cal_begin(motion_cal_t *c);
void motion_cal_add(motion_cal_t *c, float score);
/** Turns the collected scores into a baseline. CAL_NOISY means something moved; the quiet part is used. */
motion_cal_result_t motion_cal_end(motion_cal_t *c, motion_baseline_t *out);

void motion_detector_init(motion_detector_t *d, motion_baseline_t b, int sensitivity);
float motion_threshold(const motion_detector_t *d);
/** Feeds one score taken dt_ms after the last one. Returns the new state: true while something moves. */
bool motion_detector_step(motion_detector_t *d, float score, int dt_ms);
