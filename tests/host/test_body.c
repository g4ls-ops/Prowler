/*
 * Runs the body estimates on simulated rooms with real distances: router and sensor at fixed places, a person who
 * walks from point to point, hurries, moves an arm, sits and breathes, or is not there. As in test_motion.c, this
 * catches mistakes in the maths; a real room is harder.
 */
#include "body.h"
#include "motion.h"

#include <complex.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define PI 3.14159265358979f
#define WALL 0.45f /* what a wall reflects */
static unsigned long long rs = 1;
static float uni(void) { rs ^= rs << 13; rs ^= rs >> 7; rs ^= rs << 17; return (float)((rs >> 11) * (1.0 / 9007199254740992.0)); }
static float gauss(void) { return sqrtf(-2 * logf(uni() + 1e-9f)) * cosf(2 * PI * uni()); }
typedef struct { float x, y, z; } p3;
static float dist(p3 a, p3 b) { return sqrtf((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y) + (a.z - b.z) * (a.z - b.z)); }
static float wave(int k) { return 2 * PI * (2.437e9f + (float)k * 312500.f) / 3e8f; }

typedef struct {
    float w, l, snr, body, rate, breath_hz, breath_m;
    p3 router, sensor, me, goal, image[4];
    float complex fixed[53];
    float speed, arm, t, next, power, power_at; /* the router changes its power now and then */
} world_t;

static void new_world(world_t *o)
{
    memset(o, 0, sizeof(*o));
    o->w = 3 + 3 * uni(); o->l = 3.5f + 4 * uni();
    o->router = (p3){0.4f, 0.4f, 1}; o->sensor = (p3){o->w - 0.4f, o->l - 0.4f, 1};
    o->snr = 20 + 10 * uni(); o->body = 0.15f + 0.15f * uni(); o->rate = 28 + 22 * uni();
    o->breath_hz = 0.2f + 0.2f * uni(); o->breath_m = 0.004f + 0.003f * uni();
    o->me = (p3){o->w * uni(), o->l * uni(), 1.1f}; o->goal = o->me;
    /* The four walls throw a weaker copy of everything: the sensor's mirror images */
    p3 e = o->sensor;
    o->image[0] = (p3){-e.x, e.y, e.z}; o->image[1] = (p3){2 * o->w - e.x, e.y, e.z}; o->image[2] = (p3){e.x, -e.y, e.z}; o->image[3] = (p3){e.x, 2 * o->l - e.y, e.z};
    float d = dist(o->router, o->sensor);
    for (int i = 0; i < 9; i++) {
        float len = i == 0 ? d : i < 5 ? dist(o->router, o->image[i - 1]) : d + 3 + 14 * uni();
        float g = i == 0 ? 1 : i < 5 ? WALL * d / len : 0.05f + 0.12f * uni(), ph = i < 5 ? 0 : 2 * PI * uni();
        for (int k = -26; k <= 26; k++) o->fixed[k + 26] += g * cexpf(-I * (wave(k) * len + ph));
    }
}
static float echo_at(const world_t *o) { return o->body * dist(o->router, o->sensor) / (fmaxf(.4f, dist(o->me, o->router)) * fmaxf(.4f, dist(o->me, o->sensor))); }

static motion_window_t win; static motion_detector_t det; static body_t body; static motion_levels_t lev;
static float score, level[MOTION_LEVELS];
static bool detector_only, shape_only; static int which[3];
static bool good_gain = true; /* whether the chip tells the gain of its receiver */
static float heart_m, heart_hz = 1.1f; /* a beat moves the chest by a third of a millimetre */
/* Nobody breathes in a pure sine */
static float chest(float w) { return sinf(w) + 0.20f * sinf(2 * w + 0.7f) + 0.08f * sinf(3 * w + 1.3f) + 0.03f * sinf(4 * w); }
static float strength; /* RMS of the true echo over the static signal */
/* One quarter of a second. Returns the estimates. */
static const body_state_t *quarter(world_t *o, bool present, bool still)
{
    float end = o->t + 0.25f;
    while (o->next < end) {
        float dt = o->next - o->t; o->t = o->next;
        o->next += (0.6f + 0.8f * uni()) / o->rate; /* packets never come evenly */
        if (!still && o->speed > 0) {
            float go = o->speed * dt, d = dist(o->me, o->goal);
            while (d < go + 0.05f) { o->goal = (p3){0.3f + (o->w - 0.6f) * uni(), 0.3f + (o->l - 0.6f) * uni(), 1.1f}; d = dist(o->me, o->goal); }
            o->me.x += (o->goal.x - o->me.x) / d * go; o->me.y += (o->goal.y - o->me.y) / d * go;
        }
        float g = echo_at(o), path = dist(o->me, o->router) + dist(o->me, o->sensor) + 2 * o->breath_m * chest(2 * PI * o->breath_hz * o->t) + 2 * heart_m * sinf(2 * PI * heart_hz * o->t);
        float arm = dist(o->me, o->router) + dist(o->me, o->sensor) + o->arm * sinf(2 * PI * 0.7f * o->t) * sinf(2 * PI * 0.13f * o->t);
        /* Legs and arms swing about the body, up to twice as fast as it goes */
        float limb[4]; int limbs = 0;
        if (!still && o->speed > 0) {
            float d = fmaxf(0.1f, dist(o->me, o->goal)), ux = (o->goal.x - o->me.x) / d, uy = (o->goal.y - o->me.y) / d, pace = 0.45f + 0.35f * o->speed;
            for (; limbs < 4; limbs++) {
                float q = (limbs < 2 ? 0.24f : 0.17f) * fminf(1.4f, 0.6f + 0.33f * o->speed) * sinf(2 * PI * pace * o->t + (limbs % 3 ? PI : 0));
                p3 at = {o->me.x + ux * q, o->me.y + uy * q, limbs < 2 ? 0.5f : 1.1f};
                limb[limbs] = dist(at, o->router) + dist(at, o->sensor);
            }
        }
        int step = (int)(6 * uni()); float gain = 14 * powf(10, (float)step / 20), noise = powf(10, -o->snr / 20);
        bool bad = uni() < 0.01f;
        if (o->t > o->power_at) { o->power = uni() * 4; o->power_at = o->t + 15 + 60 * uni(); }
        int rate = uni() < 0.2f ? 11 : 9; /* 6 Mbit/s goes out a little louder than 24 */
        float out = powf(10, (o->power + (rate == 11 ? 1.5f : 0)) / 20);
        int8_t iq[128] = {0};
        float ss = 0, power = 0, near = dist(o->me, o->sensor), far[4];
        for (int j = 0; j < 4; j++) far[j] = dist(o->me, o->image[j]);
        for (int k = -26; k <= 26; k++) {
            if (k == 0) continue;
            float complex h = o->fixed[k + 26];
            ss += cabsf(h) * cabsf(h) / 52;
            if (present) {
                h += g * cexpf(-I * wave(k) * path) + (o->arm > 0 ? 0.4f * g * cexpf(-I * wave(k) * arm) : 0);
                for (int j = 0; j < limbs; j++) h += (j < 2 ? 0.40f : 0.20f) * g * cexpf(-I * wave(k) * limb[j]);
                for (int j = 0; j < 4; j++) h += g * WALL * near / far[j] * cexpf(-I * wave(k) * (path - near + far[j]));
            }
            h = (h + noise * (gauss() + I * gauss()) * 0.707f);
            if (bad) h = 2 * (uni() + I * uni());
            power += cabsf(h) * cabsf(h) / 52;
            int i = (k + 64) % 64;
            iq[2 * i] = (int8_t)fmaxf(-127, fminf(127, cimagf(h) * out * gain)); iq[2 * i + 1] = (int8_t)fmaxf(-127, fminf(127, crealf(h) * out * gain));
        }
        strength = g / sqrtf(ss);
        if (uni() < 0.04f) continue; /* lost */
        float now[MOTION_LEVELS];
        motion_levels(&lev, iq, 128, 4, good_gain ? (float)step + 0.25f * gauss() : 0, (int)lroundf(10 * log10f(power) + 20 * log10f(out) - 55 + 0.6f * gauss()), rate, now);
        motion_window_add(&win, iq, 128, 4, now);
        if (!detector_only) body_add(&body, iq, 128, 4, (uint32_t)(o->t * 1000) + 5000, now);
    }
    o->t = end;
    score = motion_window_score(&win); motion_window_levels(&win, level);
    bool m = motion_detector_step(&det, score, level, 250);
    return detector_only ? NULL : body_step(&body, (uint32_t)(o->t * 1000) + 5000, m, det.level < 25);
}
static void learn(world_t *o)
{
    motion_cal_t c; motion_cal_begin(&c); motion_window_reset(&win); body_reset(&body); memset(&det, 0, sizeof(det)); memset(&lev, 0, sizeof(lev));
    for (int i = 0; i < 130; i++) { quarter(o, false, true); if (i >= 10) motion_cal_add(&c, score, level); }
    motion_baseline_t b; motion_level_baseline_t lb; motion_cal_end(&c, &b, &lb); if (shape_only) lb.which = -1; which[lb.which + 1]++; motion_detector_init(&det, b, lb, 5);
}

static int fails;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("FAIL %s:%d  ", __FILE__, __LINE__); printf(__VA_ARGS__); puts(""); } } while (0)

int main(int argc, char **argv)
{
    if (argc > 1 && !strcmp(argv[1], "nogain")) { good_gain = false; argc = 1; }
    if (argc > 1 && !strcmp(argv[1], "shape")) { shape_only = true; argc = 1; }
    const int ROOMS = 60;
    static world_t o;
    FILE *trail = argc > 1 ? fopen(argv[1], "w") : NULL; /* for the app's tests: where people were and what was measured */
    const char *NAME[] = {"empty", "sits still", "moves an arm", "walks", "hurries"};
    int seen[5][5] = {{0}}, total[5] = {0};
    int breath_ok = 0, breath_wrong = 0, breath_n = 0, ghost = 0, ghost_n = 0; float ratio[4000]; int nr = 0; float sp[5] = {0};
    for (int q = 0; q < ROOMS; q++) {
        for (int kind = 0; kind < 5; kind++) {
            rs = 7777ull + (unsigned)(q * 5 + kind) * 104729ull; for (int i = 0; i < 9; i++) uni();
            new_world(&o); learn(&o);
            o.speed = kind == 3 ? 0.8f + 0.7f * uni() : kind == 4 ? 2.2f + 1.3f * uni() : 0;
            o.arm = kind == 2 ? 0.05f + 0.06f * uni() : 0;
            if (trail && kind == 3) fprintf(trail, "room %.3f %.3f %.3f %.3f %.3f %.3f\n", o.w, o.l, o.router.x, o.router.y, o.sensor.x, o.sensor.y);
            int secs = kind < 2 ? 60 : 20;
            for (int i = 0; i < secs * 4; i++) {
                const body_state_t *s = quarter(&o, kind > 0, kind < 2);
                if (trail && kind == 3 && i % 4 == 3) fprintf(trail, "%.2f %.2f %.4f %d\n", o.me.x, o.me.y, s->echo, s->activity);
                if (i < (kind < 2 ? 100 : 16)) continue;
                seen[kind][s->activity]++; total[kind]++; sp[kind] += s->speed;
                if (kind == 1) { breath_n++; if (s->breaths) { if (fabsf((float)s->breaths - 60 * o.breath_hz) <= 1.6f) breath_ok++; else breath_wrong++; } }
                if (kind == 0) { ghost_n++; ghost += s->breaths > 0; }
                if (kind == 3 && s->echo > 0.01f && nr < 4000 && i % 4 == 0) ratio[nr++] = s->echo / strength;
            }
        }
    }
    if (trail) fclose(trail);
    /* A quarter of an hour in each empty room */
    int alarms = 0; detector_only = true;
    for (int q = 0; q < ROOMS; q++) {
        rs = 31337ull + (unsigned)q * 15485863ull; for (int i = 0; i < 9; i++) uni();
        new_world(&o); learn(&o); bool was = false;
        for (int i = 0; i < 3600; i++) { quarter(&o, false, true); alarms += det.active && !was; was = det.active; }
    }
    printf("false alarms an hour: %.2f   level used: none %d, gain %d, rssi %d\n", alarms / (ROOMS * 0.25), which[0], which[1], which[2]);
    printf("%-14s %8s %8s %8s %8s %8s   m/s\n", "", "nobody", "still", "small", "walks", "fast");
    for (int k = 0; k < 5; k++) { printf("%-14s", NAME[k]); for (int a = 0; a < 5; a++) printf(" %7.1f%%", 100.0 * seen[k][a] / total[k]); printf("   %.2f\n", sp[k] / (float)total[k]); }
    for (int i = 0; i < nr; i++) for (int j = i + 1; j < nr; j++) if (ratio[j] < ratio[i]) { float t = ratio[i]; ratio[i] = ratio[j]; ratio[j] = t; }
    printf("echo measured / true: p10 %.2f  p50 %.2f  p90 %.2f\n", ratio[nr / 10], ratio[nr / 2], ratio[nr * 9 / 10]);
    printf("breathing: right %.0f%%, wrong %.1f%%, in an empty room %.2f%%\n", 100.0 * breath_ok / breath_n, 100.0 * breath_wrong / breath_n, 100.0 * ghost / ghost_n);
    if (!shape_only && good_gain) {
        #define SHARE(k, a) (100.f * (float)seen[k][a] / (float)total[k])
        CHECK(alarms == 0, "%d false alarms", alarms);
        CHECK(SHARE(3, ACT_NOBODY) < 12, "a walk is missed too often");
        CHECK(SHARE(3, ACT_FAST) < 5, "a walk looks like a run"); /* worse than the other way round */
        CHECK(SHARE(4, ACT_FAST) > 30, "a run looks like a walk");
        CHECK(SHARE(0, ACT_NOBODY) > 99, "ghosts");
        CHECK(breath_ok > breath_n * 6 / 10 && breath_wrong < breath_n / 50, "breathing");
        CHECK(ratio[nr / 2] > 0.7f && ratio[nr / 2] < 1.4f, "echo strength");
    }
    /* A silent sensor, damaged data and a clock that wraps must not upset anything */
    body_reset(&body);
    int8_t junk[128]; const float none[MOTION_LEVELS] = {0};
    CHECK(body_step(&body, 0, false, true)->activity == ACT_NOBODY && body.s.echo == 0, "something without data");
    for (int i = 0; i < 3000; i++) {
        for (int j = 0; j < 128; j++) junk[j] = (int8_t)(256 * uni());
        body_add(&body, junk, i % 7 ? 128 : (size_t)(200 * uni()) & 126, 4, 0xFFFF0000u + (unsigned)i * 20, none);
        if (i % 12 == 0) { const body_state_t *b = body_step(&body, 0xFFFF0000u + (unsigned)i * 20, i & 512, !(i & 512)); CHECK(isfinite(b->echo) && isfinite(b->speed) && b->breaths >= 0 && b->breaths < 60, "junk in, nonsense out"); }
    }
    puts(fails ? "FAILED" : "all passed");
    return fails != 0;
}
