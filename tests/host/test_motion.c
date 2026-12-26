/*
 * Runs the detector on a simulated room: fixed reflections, a changing receiver gain, noise, lost and
 * damaged packets, and a person as a moving reflection. A simulation is not a room; it catches mistakes in
 * the maths, not every false alarm.
 */
#include "motion.h"

#include <complex.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>

#define PI 3.14159265358979f
static unsigned long long rs = 88172645463325252ull;
static float uni(void) { rs ^= rs << 13; rs ^= rs >> 7; rs ^= rs << 17; return (float)((rs >> 11) * (1.0 / 9007199254740992.0)); }
static float gauss(void) { return sqrtf(-2 * logf(uni() + 1e-9f)) * cosf(2 * PI * uni()); }

typedef struct { float snr_db, body, speed, breath, fan, glitch; int pps; } room_t;
static float complex fixed[64];
static float wave(int k) { return 2 * PI * (2.437e9f + (float)(k < 32 ? k : k - 64) * 312500.f) / 3e8f; }
static void new_room(void)
{
    for (int k = 0; k < 64; k++) fixed[k] = 0;
    for (int i = 0; i < 6; i++) {
        float g = i ? 0.15f + 0.35f * uni() : 1, d = i ? 3 + 18 * uni() : 3, p = 2 * PI * uni();
        for (int k = 0; k < 64; k++) fixed[k] += g * cexpf(-I * (wave(k) * d + p));
    }
}

static void reading(const room_t *r, float t, int8_t *iq)
{
    float gain = 18 + 14 * uni();
    float noise = powf(10, -r->snr_db / 20);
    bool bad = uni() < r->glitch;
    float d = 7 + r->speed * 2 * t + r->breath * 0.01f * sinf(2 * PI * 0.27f * t);
    for (int k = 0; k < 64; k++) {
        if (k == 0 || (k > 26 && k < 38)) { iq[2 * k] = iq[2 * k + 1] = 0; continue; }
        float complex h = fixed[k];
        if (r->body > 0) h += r->body * cexpf(-I * wave(k) * d);
        if (r->fan > 0) h += r->fan * cexpf(-I * wave(k) * (5 + 0.06f * sinf(2 * PI * 2.2f * t)));
        h += noise * (gauss() + I * gauss()) * 0.707f;
        if (bad) h = 2 * (uni() + I * uni());
        float re = crealf(h) * gain, im = cimagf(h) * gain;
        iq[2 * k] = (int8_t)fmaxf(-127, fminf(127, im));
        iq[2 * k + 1] = (int8_t)fmaxf(-127, fminf(127, re));
    }
}

static motion_window_t w;
static const float FLAT[MOTION_LEVELS] = {0}, NONE[MOTION_LEVELS] = {-1, -1}; /* here only the shape of the signal; test_body.c has its strength */
static motion_level_baseline_t lb = {.which = -1};
static float now;
static float quarter(const room_t *r) /* 250 ms of readings, then a score */
{
    int n = r->pps / 4;
    for (int i = 0; i < n; i++) { int8_t iq[128]; if (uni() > 0.03f) { reading(r, now, iq); motion_window_add(&w, iq, 128, 4, FLAT); } now += 1.f / (float)r->pps; }
    return motion_window_score(&w);
}
static motion_cal_result_t calibrate(const room_t *r, motion_baseline_t *b)
{
    motion_cal_t c; motion_cal_begin(&c); motion_window_reset(&w);
    for (int i = 0; i < 120; i++) motion_cal_add(&c, quarter(r), NONE);
    return motion_cal_end(&c, b, &lb);
}

static int fails;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("FAIL %s:%d  ", __FILE__, __LINE__); printf(__VA_ARGS__); puts(""); } } while (0)

int main(void)
{
    const int ROOMS = 40;
    printf("sens  false/h   walk found  delay p50/p90 s   sitting flagged   ends in s\n");
    static const int SENS[] = {1, 3, 5, 7, 9, 10};
    for (int si = 0; si < 6; si++) {
        int sens = SENS[si];
        int false_n = 0, found = 0, sit = 0, ended = 0; float delay[64], end_s = 0; int nd = 0;
        for (int q = 0; q < ROOMS; q++) {
            rs = 1234567ull + (unsigned)q * 7919ull; new_room();
            room_t r = {.snr_db = 20 + 12 * uni(), .body = 0, .glitch = 0.01f, .pps = 25 + (int)(50 * uni())};
            motion_baseline_t b; motion_cal_result_t res = calibrate(&r, &b);
            CHECK(res == CAL_OK, "quiet calibration said %d", res);
            motion_detector_t d; motion_detector_init(&d, b, lb, sens);
            bool was = false;
            for (int i = 0; i < 4 * 900; i++) { bool m = motion_detector_step(&d, quarter(&r), NONE, 250); if (m && !was) false_n++; was = m; }
            room_t p = r; p.body = 0.10f + 0.20f * uni(); p.speed = 0.3f + 0.9f * uni();
            motion_detector_init(&d, d.b, lb, sens);
            for (int i = 0; i < 40; i++) if (motion_detector_step(&d, quarter(&p), NONE, 250)) { delay[nd++] = (float)(i + 1) / 4; found++; break; }
            if (d.active) { for (int i = 0; i < 80; i++) if (!motion_detector_step(&d, quarter(&r), NONE, 250)) { ended++; end_s += (float)(i + 1) / 4; break; } }
            room_t s = r; s.body = 0.15f; s.breath = 0.5f; motion_window_reset(&w); motion_detector_init(&d, d.b, lb, sens);
            for (int i = 0; i < 240; i++) if (motion_detector_step(&d, quarter(&s), NONE, 250)) { sit++; break; }
        }
        for (int i = 0; i < nd; i++) for (int j = i + 1; j < nd; j++) if (delay[j] < delay[i]) { float t = delay[i]; delay[i] = delay[j]; delay[j] = t; }
        printf("%4d  %6.2f   %5d/%d   %6.2f / %.2f   %8d/%d   %10.1f\n", sens, (double)false_n / (ROOMS * 0.25), found, ROOMS, nd ? delay[nd / 2] : -1, nd ? delay[nd * 9 / 10] : -1, sit, ROOMS, ended ? end_s / (float)ended : -1);
        if (sens == 5) {
            CHECK(false_n == 0, "false alarms at the default sensitivity: %d", false_n);
            CHECK(found >= ROOMS * 9 / 10, "walking found in %d of %d rooms", found, ROOMS);
            CHECK(ended == found, "motion never ended in %d rooms", found - ended);
            CHECK(nd && delay[nd * 9 / 10] <= 3, "too slow");
        }
    }
    /* Calibration while someone walks is noticed and still gives a usable baseline */
    rs = 99; new_room();
    room_t r = {.snr_db = 26, .pps = 50}, p = r; p.body = 0.25f; p.speed = 0.8f;
    motion_baseline_t good, bad; calibrate(&r, &good);
    motion_cal_t c; motion_cal_begin(&c); motion_window_reset(&w);
    for (int i = 0; i < 120; i++) motion_cal_add(&c, quarter(i > 40 && i < 90 ? &p : &r), NONE);
    CHECK(motion_cal_end(&c, &bad, &lb) == CAL_NOISY, "a walk during calibration was not noticed");
    CHECK(fabsf(bad.base - good.base) < 0.35f * good.base, "baseline %f vs %f", bad.base, good.base);
    motion_cal_begin(&c); CHECK(motion_cal_end(&c, &bad, &lb) == CAL_NO_DATA, "empty calibration");
    /* The spectrum puts every subcarrier at its own frequency, for both layouts */
    for (int layout = 0; layout < 2; layout++) {
        int n = layout ? 53 : 64;
        int8_t iq[128] = {0};
        for (int k = -26; k <= 26; k++) { int at = layout ? k + 26 : (k + 64) % 64; iq[2 * at + 1] = (int8_t)(k == 0 ? 0 : 60 + k); }
        motion_window_reset(&w);
        float a[MOTION_TONES], d[MOTION_TONES];
        CHECK(!motion_window_spectrum(&w, a, d), "a spectrum without data");
        for (int i = 0; i < 80; i++) motion_window_add(&w, iq, (size_t)(2 * n), 0, FLAT);
        CHECK(motion_window_spectrum(&w, a, d), "no spectrum");
        for (int t = 1; t < MOTION_TONES; t++) CHECK(a[t] > a[t - 1], "layout %d: subcarrier %d out of order", layout, t - 26);
        CHECK(d[10] < 1e-3f, "a still signal wobbles");
    }
    /* Bad input */
    int8_t z[128] = {0}; motion_window_reset(&w);
    CHECK(!motion_window_add(&w, z, 128, 4, FLAT), "all zeros accepted");
    CHECK(!motion_window_add(&w, z, 10, 0, FLAT), "short reading accepted");
    CHECK(motion_window_score(&w) < 0, "score without data");
    int8_t big[600]; for (int i = 0; i < 600; i++) big[i] = (int8_t)(i % 90 + 3);
    CHECK(motion_window_add(&w, big, 600, 0, FLAT) && w.sc == MOTION_SC, "long reading");
    CHECK(motion_window_add(&w, big, 106, 0, FLAT) && w.sc == 53 && w.count == 0, "a new layout must restart the window");
    puts(fails ? "FAILED" : "all passed");
    return fails != 0;
}
