#include "body.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#include "motion.h"

#define ONE 4096          /* average strength */
#define SPAN_MS 2000      /* what speed is measured over */
#define HALF_WAVE 0.0615f /* metres at 2437 MHz: a body that moves this far turns the echo once */
#define SLOW 0.10f        /* m/s: a chest moves slower than this */
#define SLOW_MS 200
#define BREATH_MIN 80     /* 16 s of quiet before breathing can be judged */
#define BREATH_BINS 37    /* 9 .. 36 a minute, 0.75 apart */
#define NOISE_BINS 16     /* 0.75 .. 2.25 Hz, where nobody breathes */

void body_reset(body_t *b) { memset(b, 0, sizeof(*b)); }

/* A whole turn is 1024 steps. Integers, because the ESP32-C5 has no floating point unit. */
static int16_t s_sin[1024];
static void table(void)
{
    if (s_sin[256]) return;
    for (int i = 0; i < 1024; i++) s_sin[i] = (int16_t)lrintf(16383.f * sinf((float)i * 6.2831853f / 1024.f));
}
#define SIN(i) s_sin[(i) & 1023]
#define COS(i) s_sin[((i) + 256) & 1023]

void body_add(body_t *b, const int8_t *iq, size_t len, size_t skip, uint32_t ms, const float level[BODY_LEVELS])
{
    int n = (int)(len / 2);
    if (n > MOTION_SC) n = MOTION_SC;
    float a[BODY_TONES], total = 0;
    int used = 0;
    for (int t = 0; t < BODY_TONES; t++) {
        /* -26,-25 | ... | -2,-1 | 1,2 | ... | 25,26 */
        int k = t < BODY_TONES / 2 ? 2 * t - 26 : 2 * t - 25;
        float s = 0;
        int m = 0;
        for (int j = 0; j < 2; j++) {
            int i = motion_place(n, k + j);
            if (i < 0 || (size_t)(2 * i) < skip) continue;
            float im = iq[2 * i], re = iq[2 * i + 1];
            s += sqrtf(im * im + re * re);
            m++;
        }
        a[t] = m ? s / (float)m : -1.f;
        if (m) { total += a[t]; used++; }
    }
    if (used < BODY_TONES - 4 || total < (float)used) return;
    float to = (float)ONE * (float)used / total;
    int16_t *row = b->fast[b->head];
    for (int t = 0; t < BODY_TONES; t++) {
        float v = (a[t] < 0 ? a[t ? t - 1 : t + 1] : a[t]) * to;
        row[t] = v < 0 ? ONE : v > 32000.f ? 32000 : (int16_t)v;
    }
    for (int i = 0; i < BODY_LEVELS; i++) {
        float v = level[i] * (float)ONE;
        row[BODY_TONES + i] = v > 32000.f ? 32000 : v < -32000.f ? -32000 : (int16_t)v;
    }
    b->ms[b->head] = ms;

    uint32_t slot = ms / SLOW_MS;
    if (slot != b->slot) {
        /* A silent router leaves holes; the value before the hole fills short ones, a long one starts over */
        uint32_t gap = slot - b->slot;
        if (b->sum_n == 0 || gap > 10) {
            b->slow_count = 0;
        } else {
            for (uint32_t g = 0; g < gap; g++) {
                int16_t *to_row = b->slow[b->slow_head];
                for (int t = 0; t < BODY_CH; t++) to_row[t] = (int16_t)(b->sum[t] / b->sum_n);
                b->slow_head = (b->slow_head + 1) % BODY_SLOW;
                if (b->slow_count < BODY_SLOW) b->slow_count++;
            }
        }
        b->slot = slot;
        b->sum_n = 0;
        memset(b->sum, 0, sizeof(b->sum));
    }
    /* A damaged packet differs a lot from the one before; leave it out of the averages */
    const int16_t *prev = b->fast[(b->head + BODY_ROWS - 1) % BODY_ROWS];
    int32_t far = 0;
    if (b->count) for (int t = 0; t < BODY_TONES; t++) far += abs(row[t] - prev[t]);
    if (far < BODY_TONES * ONE / 3 || b->sum_n == 0) {
        for (int t = 0; t < BODY_CH; t++) b->sum[t] += row[t];
        b->sum_n++;
    }
    b->head = (b->head + 1) % BODY_ROWS;
    if (b->count < BODY_ROWS) b->count++;
}

static int cmp_float(const void *x, const void *y)
{
    float a = *(const float *)x, b = *(const float *)y;
    return (a > b) - (a < b);
}

/* Channels work in groups: 0 = the tones, 1 and 2 = a level each */
#define GROUPS (1 + BODY_LEVELS)
static inline int group(int t) { return t < BODY_TONES ? 0 : t - BODY_TONES + 1; }

/* Power of the last two seconds in each bin, and the variance, for each group. Returns readings per second, 0 = too few. */
static float fast_spectrum(const body_t *b, uint32_t now, float p[GROUPS][BODY_BINS], float var[GROUPS])
{
    static int row[BODY_ROWS];
    static float dist[BODY_ROWS], sorted[BODY_ROWS];
    static int32_t w[BODY_ROWS];
    int n = 0;
    for (int k = 0; k < b->count; k++) {
        int i = (b->head + BODY_ROWS - 1 - k) % BODY_ROWS;
        if (now - b->ms[i] > SPAN_MS) break;
        row[n++] = i;
    }
    if (n < 24) return 0;
    int32_t mean[BODY_CH];
    for (int t = 0; t < BODY_TONES; t++) {
        int32_t s = 0;
        for (int k = 0; k < n; k++) s += b->fast[row[k]][t];
        mean[t] = s / n;
    }
    for (int k = 0; k < n; k++) {
        int64_t d = 0;
        for (int t = 0; t < BODY_TONES; t++) { int32_t v = b->fast[row[k]][t] - mean[t]; d += v * v; }
        sorted[k] = dist[k] = (float)d;
    }
    qsort(sorted, (size_t)n, sizeof(float), cmp_float);
    float limit = 6.f * sorted[n / 2] + 1.f;
    int m = 0;
    for (int k = 0; k < n; k++) if (dist[k] <= limit) row[m++] = row[k];
    if (m < 20) return 0;

    for (int t = 0; t < BODY_CH; t++) {
        int32_t s = 0;
        for (int k = 0; k < m; k++) s += b->fast[row[k]][t];
        mean[t] = s / m;
    }
    const float WIDTH[GROUPS] = {BODY_TONES, 1, 1};
    float w2 = 0;
    memset(var, 0, GROUPS * sizeof(float));
    for (int k = 0; k < m; k++) {
        for (int t = 0; t < BODY_CH; t++) { float v = (float)(b->fast[row[k]][t] - mean[t]); var[group(t)] += v * v; }
        /* A window that fades in and out keeps slow movement from leaking into the fast bins */
        int turn = (int)((now - b->ms[row[k]]) * 512u / SPAN_MS);
        w[k] = SIN(turn) >> 7; /* 0 .. 127, squared below */
        w[k] = w[k] * w[k] >> 7;
        w2 += (float)(w[k] * w[k]);
    }
    for (int g = 0; g < GROUPS; g++) var[g] /= (float)m * WIDTH[g] * (float)ONE * (float)ONE;
    for (int f = 0; f < BODY_BINS; f++) {
        int32_t c[BODY_CH] = {0}, s[BODY_CH] = {0};
        for (int k = 0; k < m; k++) {
            /* bin f is (f + 1) / 2 Hz; ms * 1024 / 1000 steps per Hz */
            int turn = (int)((uint64_t)b->ms[row[k]] * (uint32_t)(f + 1) * 512u / 1000u & 1023u);
            int32_t cw = COS(turn) * w[k] >> 10, sw = SIN(turn) * w[k] >> 10; /* 11 bits */
            const int16_t *x = b->fast[row[k]];
            for (int t = 0; t < BODY_CH; t++) {
                int32_t v = x[t] - mean[t];
                c[t] += v * cw >> 8;
                s[t] += v * sw >> 8;
            }
        }
        float e[GROUPS] = {0};
        for (int t = 0; t < BODY_CH; t++) e[group(t)] += (float)c[t] * (float)c[t] + (float)s[t] * (float)s[t];
        /* 16383 >> 10 >> 8 is a factor of 1/16; the result is the variance per bin of plain noise */
        for (int g = 0; g < GROUPS; g++) p[g][f] = e[g] * 256.f / (w2 * WIDTH[g] * (float)ONE * (float)ONE);
    }
    uint32_t took = now - b->ms[row[m - 1]];
    return took > 500 ? (float)m * 1000.f / (float)took : 0;
}

/* One steady rhythm in a set of powers. Breaths a minute, 0 = none. A single channel is less even, so it must stand out more. */
static float rhythm(const float p[BREATH_BINS], float noise[NOISE_BINS], float over_rest, float over_noise)
{
    int best = 0;
    for (int f = 1; f < BREATH_BINS; f++) if (p[f] > p[best]) best = f;
    if (best == 0 || best == BREATH_BINS - 1) return 0; /* the end of a slope, not a peak */
    /* A breath stands out from the rest of its own band and from the band above it */
    float rest[BREATH_BINS];
    int m = 0;
    for (int f = 0; f < BREATH_BINS; f++) if (abs(f - best) > 6) rest[m++] = p[f];
    qsort(rest, (size_t)m, sizeof(float), cmp_float);
    qsort(noise, NOISE_BINS, sizeof(float), cmp_float);
    if (p[best] < over_rest * rest[m * 3 / 4] || p[best] < over_noise * noise[NOISE_BINS / 2]) return 0;
    float l = p[best - 1], r = p[best + 1], shift = 0.5f * (l - r) / (l - 2.f * p[best] + r - 1e-9f);
    return 9.f + 0.75f * ((float)best + shift);
}

/* Looks for breathing in the last 25 quiet seconds. Breaths a minute, 0 = none. */
static float breathing(const body_t *b)
{
    int n = b->slow_count;
    if (n < BREATH_MIN) return 0;
    static float p[GROUPS][BREATH_BINS], noise[GROUPS][NOISE_BINS];
    static int32_t x[BODY_SLOW];
    memset(p, 0, sizeof(p));
    memset(noise, 0, sizeof(noise));
    for (int t = 0; t < BODY_CH; t++) {
        /* Without its straight line, so that slow drift does not look like a slow breath */
        int64_t s = 0, sk = 0;
        for (int k = 0; k < n; k++) {
            x[k] = b->slow[(b->slow_head + BODY_SLOW - n + k) % BODY_SLOW][t];
            s += x[k];
            sk += (int64_t)x[k] * (2 * k - n + 1);
        }
        float mean = (float)s / (float)n, slope = 3.f * (float)sk / ((float)n * ((float)n * (float)n - 1.f));
        for (int k = 0; k < n; k++) {
            float v = (float)x[k] - mean - slope * (float)(2 * k - n + 1);
            int32_t win = SIN(k * 512 / n) >> 7;
            x[k] = (int32_t)(v * 2.f) * win >> 6;
        }
        for (int f = 0; f < BREATH_BINS + NOISE_BINS; f++) {
            /* Steps of 1/65536 turn per 200 ms: 9 a minute is 0.15 Hz is 0.03 turns */
            uint32_t step = f < BREATH_BINS ? (uint32_t)(1966 + f * 164) : (uint32_t)(9830 + (f - BREATH_BINS) * 1311);
            int64_t c = 0, q = 0;
            uint32_t at = 0;
            for (int k = 0; k < n; k++, at += step) {
                int turn = (int)(at >> 6 & 1023);
                c += (int64_t)x[k] * COS(turn);
                q += (int64_t)x[k] * SIN(turn);
            }
            float cf = (float)(c >> 14), qf = (float)(q >> 14), e = cf * cf + qf * qf;
            if (f < BREATH_BINS) p[group(t)][f] += e; else noise[group(t)][f - BREATH_BINS] += e;
        }
    }
    float r = rhythm(p[0], noise[0], 3.2f, 4.f);
    for (int g = 1; g < GROUPS && r <= 0; g++) r = rhythm(p[g], noise[g], 9.f, 14.f);
    return r;
}

const body_state_t *body_step(body_t *b, uint32_t ms, bool moving, bool calm)
{
    table();
    body_state_t *s = &b->s;
    float p[GROUPS][BODY_BINS], var[GROUPS];
    float rate = fast_spectrum(b, ms, p, var);
    if (rate <= 0) {
        s->echo = s->speed = 0;
        memset(s->spectrum, 0, sizeof(s->spectrum));
    } else {
        if (calm && !moving) {
            /* Learn the quiet room: fast at first, then slowly */
            float k = b->calm_n < 40 ? 1.f / (float)(b->calm_n + 1) : 0.02f;
            for (int f = 0; f < BODY_BINS; f++) {
                b->calm[f] += (p[0][f] - b->calm[f]) * k;
                for (int i = 0; i < BODY_LEVELS; i++) b->level_calm[i][f] += (p[i + 1][f] - b->level_calm[i][f]) * k;
            }
            b->calm_var += (var[0] - b->calm_var) * k;
            for (int i = 0; i < BODY_LEVELS; i++) b->level_var[i] += (var[i + 1] - b->level_var[i]) * k;
            b->calm_n++;
        }
        /* The level that was steadier in the quiet room, unless that was a restless one too: 8% */
        int best = b->level_var[0] <= b->level_var[1] ? 0 : 1;
        const float *level = b->calm_n >= 20 && b->level_var[best] < 0.0064f ? p[best + 1] : NULL;
        /* Before the first quiet second only the loudest part of the spectrum counts */
        float sorted[BODY_BINS];
        memcpy(sorted, p[0], sizeof(sorted));
        qsort(sorted, BODY_BINS, sizeof(float), cmp_float);
        float guess = sorted[BODY_BINS / 4];
        int top = (int)(rate * 0.92f); /* half the rate in half hertz, less a little */
        if (top > BODY_BINS) top = BODY_BINS;
        float extra[BODY_BINS], sum = 0;
        for (int f = 0; f < BODY_BINS; f++) {
            float quiet = b->calm_n >= 4 ? b->calm[f] : guess;
            float over = (p[0][f] + 1e-12f) / (quiet + 1e-12f);
            extra[f] = over > 2.f ? p[0][f] - quiet : 0;
            if (level) {
                /* One channel jumps about more than the mean of 26, so it has to rise further to count */
                float still = b->level_calm[best][f], more = (level[f] + 1e-12f) / (still + 1e-12f);
                if (more > 5.f) extra[f] += level[f] - still;
                if (more * 0.4f > over) over = more * 0.4f;
            }
            float db = 10.f * log10f(over);
            s->spectrum[f] = f >= top || db < 0 ? 0 : db > 42.f ? 252 : (uint8_t)(db * 6.f);
            if (f >= top) extra[f] = 0;
            sum += extra[f];
        }
        float more = var[0] - (b->calm_n >= 4 ? b->calm_var : guess);
        if (more < 0) more = 0;
        if (level && var[best + 1] > 1.5f * b->level_var[best]) more += var[best + 1] - b->level_var[best];
        s->echo = sqrtf(2.f * more);
        /* The bin below which 85% of the movement lies */
        float now = 0;
        if (moving && sum > 0) {
            float part = 0;
            int f = 0;
            for (; f < BODY_BINS; f++) { part += extra[f]; if (part >= 0.85f * sum) break; }
            now = 0.5f * (float)(f + 1) * HALF_WAVE;
        }
        b->speeds[b->speed_at] = now;
        b->speed_at = (b->speed_at + 1) % 12;
        /* The third highest of the last three seconds: walking along the zones hides the speed for a moment */
        float v[12];
        memcpy(v, b->speeds, sizeof(v));
        qsort(v, 12, sizeof(float), cmp_float);
        s->speed = moving ? v[9] : 0;
    }

    /* A strong breath near the link can be movement to the detector; it is too slow to be anything else */
    if (moving && (b->speeds[(b->speed_at + 11) % 12] > SLOW || s->speed > SLOW)) {
        b->slow_count = 0;
        memset(b->found, 0, sizeof(b->found));
        s->breaths = 0;
    } else if (++b->evals % 4 == 0) {
        b->found[b->found_at] = breathing(b);
        b->found_at = (b->found_at + 1) % 5;
        /* Four of the last five seconds must agree */
        float v[5];
        memcpy(v, b->found, sizeof(v));
        qsort(v, 5, sizeof(float), cmp_float);
        bool agree = (v[1] > 0 && v[4] - v[1] < 2.f) || (v[0] > 0 && v[3] - v[0] < 2.f) || (v[1] > 0 && v[3] - v[1] < 1.5f && s->breaths);
        s->breaths = agree ? (int)lroundf(v[2]) : 0;
    }

    /* Two seconds on end: legs and arms make a normal walk look fast for a moment */
    b->fast_n = moving && s->speed >= 0.75f ? b->fast_n + 1 : 0;
    if (s->breaths) s->activity = ACT_STILL;
    else if (!moving) s->activity = ACT_NOBODY;
    else s->activity = b->fast_n >= 8 ? ACT_FAST : s->speed >= 0.24f ? ACT_WALK : ACT_SMALL;
    return s;
}
