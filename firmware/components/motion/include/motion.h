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
#define MOTION_LEVELS 2    /* strength of the whole signal: after gain correction, and from the RSSI */
#define MOTION_RATES 32

/*
 * An echo close to the direct path moves all subcarriers up and down together. The shape of the signal does not show
 * that, only its strength does, and the strength has to be cleaned of what the receiver and the router do to it.
 */
typedef struct {
    float off[MOTION_RATES][MOTION_LEVELS]; /* how much louder than the rest the router sends at each rate */
    uint16_t n[MOTION_RATES];
    float now[MOTION_LEVELS]; /* mean of the last few packets */
    bool any;
} motion_levels_t;

typedef struct {
    float ring[MOTION_WIN][MOTION_SC];
    float level[MOTION_WIN][MOTION_LEVELS];
    float prev[2][MOTION_SC]; /* last two raw readings, for a median of three */
    int sc;                   /* subcarriers per reading, 0 before the first */
    int head, count, seen;
} motion_window_t;

typedef struct {
    float base;  /* typical score of the empty room */
    float sigma; /* how much that score varies */
} motion_baseline_t;

typedef struct {
    int which; /* the level that was steadier in the empty room, -1 = neither is any good */
    motion_baseline_t b;
} motion_level_baseline_t;

typedef struct {
    motion_baseline_t b;
    motion_level_baseline_t lb;
    int sensitivity; /* 1 (dull) .. 10 (sharp) */
    bool active;
    int above;       /* recent evaluations over the threshold, as a bit history */
    int above_level;
    int quiet_ms;
    int level;       /* 0..100, 50 = threshold */
} motion_detector_t;

typedef struct {
    float score[MOTION_CAL_MAX];
    float level[MOTION_LEVELS][MOTION_CAL_MAX];
    int n;
} motion_cal_t;

typedef enum { CAL_OK = 0, CAL_NOISY = 1, CAL_NO_DATA = 2 } motion_cal_result_t;

/** Strength of one packet, as if all were sent at the same rate, as natural logarithms. gain_db = what the receiver amplified it by. */
void motion_levels(motion_levels_t *l, const int8_t *iq, size_t len, size_t skip, float gain_db, int rssi, int rate, float out[MOTION_LEVELS]);

void motion_window_reset(motion_window_t *w);
/** Adds one CSI reading: pairs of signed bytes (imaginary, real). skip = leading bytes that are not valid. */
bool motion_window_add(motion_window_t *w, const int8_t *iq, size_t len, size_t skip, const float level[MOTION_LEVELS]);
/** Wobble of the subcarriers over the window, or a negative number while there is too little data. */
float motion_window_score(const motion_window_t *w);
/** Wobble of the strength. One jump, such as a router that changes its power, does not count. Negative = too little data. */
void motion_window_levels(const motion_window_t *w, float out[MOTION_LEVELS]);

/** Strength and wobble of every subcarrier, lowest frequency first, 312.5 kHz apart around the channel's centre. False while there is too little data. */
bool motion_window_spectrum(const motion_window_t *w, float amp[MOTION_TONES], float dev[MOTION_TONES]);

/** Index of subcarrier k (-26..26) in a reading of sc subcarriers, or -1. */
int motion_place(int sc, int k);

void motion_cal_begin(motion_cal_t *c);
void motion_cal_add(motion_cal_t *c, float score, const float level[MOTION_LEVELS]);
/** Turns the collected scores into a baseline. CAL_NOISY means something moved; the quiet part is used. */
motion_cal_result_t motion_cal_end(motion_cal_t *c, motion_baseline_t *out, motion_level_baseline_t *level);

void motion_detector_init(motion_detector_t *d, motion_baseline_t b, motion_level_baseline_t level, int sensitivity);
float motion_threshold(const motion_detector_t *d);
/** Feeds one score, and the scores of the levels, taken dt_ms after the last ones. Returns the new state: true while something moves. */
bool motion_detector_step(motion_detector_t *d, float score, const float level[MOTION_LEVELS], int dt_ms);
