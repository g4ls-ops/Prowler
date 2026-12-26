#include "motion.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#define HOLD_MS 4000      /* motion ends after this much quiet */
#define DRIFT_MS 300000.f /* how slowly the baseline follows the room */

void motion_levels(motion_levels_t *l, const int8_t *iq, size_t len, size_t skip, float gain_db, int rssi, int rate, float out[MOTION_LEVELS])
{
    const float NEPER = 0.1151293f; /* per dB */
    int64_t e = 0;
    int n = 0;
    for (size_t i = skip; i + 1 < len; i += 2) {
        int im = iq[i], re = iq[i + 1];
        if (im == 0 && re == 0) continue;
        e += im * im + re * re;
        n++;
    }
    out[0] = n ? 0.5f * logf((float)e / (float)n + 0.1f) - gain_db * NEPER : 0;
    out[1] = (float)(rssi + 50) * NEPER;
    rate &= MOTION_RATES - 1;
    if (!l->any) { memcpy(l->now, out, sizeof(l->now)); l->any = true; }
    /* Compared with the packets around it, so a change of power, which hits all rates, leaves the differences alone */
    if (l->n[rate] < 400) l->n[rate]++;
    for (int i = 0; i < MOTION_LEVELS; i++) {
        l->off[rate][i] += (out[i] - l->now[i] - l->off[rate][i]) / (float)l->n[rate];
        out[i] -= l->off[rate][i];
        l->now[i] += (out[i] - l->now[i]) / 16.f;
    }
}

void motion_window_reset(motion_window_t *w) { memset(w, 0, sizeof(*w)); }

static float median3(float a, float b, float c)
{
    if (a > b) { float t = a; a = b; b = t; }
    if (b > c) b = c;
    return a > b ? a : b;
}

bool motion_window_add(motion_window_t *w, const int8_t *iq, size_t len, size_t skip, const float level[MOTION_LEVELS])
{
    int n = (int)(len / 2);
    if (n > MOTION_SC) n = MOTION_SC;
    if (n < 16) return false;
    if (w->sc != n) {
        motion_window_reset(w);
        w->sc = n;
    }
    float a[MOTION_SC];
    float sum = 0;
    int used = 0;
    for (int i = 0; i < n; i++) {
        float im = iq[2 * i], re = iq[2 * i + 1];
        a[i] = (size_t)(2 * i) < skip ? 0.f : sqrtf(im * im + re * re);
        if (a[i] > 0) { sum += a[i]; used++; }
    }
    if (used < 12) return false;
    /* Divide by the mean: the receiver changes its gain from packet to packet, and that is not motion */
    float mean = sum / (float)used;
    if (mean < 1.f) return false;
    for (int i = 0; i < n; i++) a[i] /= mean;

    if (w->seen >= 2) {
        /* A median of three readings drops single bad packets */
        float *row = w->ring[w->head];
        for (int i = 0; i < n; i++) row[i] = median3(w->prev[0][i], w->prev[1][i], a[i]);
        memcpy(w->level[w->head], level, sizeof(w->level[0]));
        w->head = (w->head + 1) % MOTION_WIN;
        if (w->count < MOTION_WIN) w->count++;
    } else {
        w->seen++;
    }
    memcpy(w->prev[0], w->prev[1], sizeof(a));
    memcpy(w->prev[1], a, sizeof(a));
    return true;
}

static int cmp_float(const void *x, const void *y)
{
    float a = *(const float *)x, b = *(const float *)y;
    return (a > b) - (a < b);
}

float motion_window_score(const motion_window_t *w)
{
    if (w->count < MOTION_WIN / 2) return -1.f;
    /* Damaged packets stand far away from all the others; motion spreads over the whole window */
    float mean[MOTION_SC], dist[MOTION_WIN], sorted[MOTION_WIN];
    for (int i = 0; i < w->sc; i++) {
        mean[i] = 0;
        for (int k = 0; k < w->count; k++) mean[i] += w->ring[k][i];
        mean[i] /= (float)w->count;
    }
    for (int k = 0; k < w->count; k++) {
        dist[k] = 0;
        for (int i = 0; i < w->sc; i++) dist[k] += (w->ring[k][i] - mean[i]) * (w->ring[k][i] - mean[i]);
        sorted[k] = dist[k];
    }
    qsort(sorted, (size_t)w->count, sizeof(float), cmp_float);
    float limit = 6.f * sorted[w->count / 2]; /* squared, so about 2.5 times the usual distance */
    int rows = 0;
    for (int k = 0; k < w->count; k++) rows += dist[k] <= limit;
    if (rows < MOTION_WIN / 4) return -1.f;

    float dev[MOTION_SC];
    int m = 0;
    for (int i = 0; i < w->sc; i++) {
        float s = 0, q = 0;
        for (int k = 0; k < w->count; k++) if (dist[k] <= limit) s += w->ring[k][i];
        s /= (float)rows;
        if (s < 0.05f) continue; /* unused or faded subcarrier: only noise */
        for (int k = 0; k < w->count; k++) {
            if (dist[k] > limit) continue;
            float d = w->ring[k][i] - s;
            q += d * d;
        }
        dev[m++] = sqrtf(q / (float)rows);
    }
    if (m < 8) return -1.f;
    /* Mean without the loudest and calmest tenth */
    qsort(dev, (size_t)m, sizeof(float), cmp_float);
    int cut = m / 10;
    float s = 0;
    for (int i = cut; i < m - cut; i++) s += dev[i];
    return s / (float)(m - 2 * cut);
}

static float spread(float *x, int n)
{
    float d[MOTION_WIN];
    memcpy(d, x, (size_t)n * sizeof(float));
    qsort(d, (size_t)n, sizeof(float), cmp_float);
    float mid = d[n / 2];
    for (int i = 0; i < n; i++) d[i] = fabsf(x[i] - mid);
    qsort(d, (size_t)n, sizeof(float), cmp_float);
    n -= n / 10; /* without the farthest tenth: damaged packets */
    float q = 0;
    for (int i = 0; i < n; i++) q += d[i] * d[i];
    return sqrtf(q / (float)n);
}

void motion_window_levels(const motion_window_t *w, float out[MOTION_LEVELS])
{
    int half = w->count / 2;
    for (int i = 0; i < MOTION_LEVELS; i++) {
        out[i] = -1.f;
        if (w->count < MOTION_WIN / 2) continue;
        float x[MOTION_WIN];
        for (int k = 0; k < w->count; k++) x[k] = w->level[(w->head + MOTION_WIN - w->count + k) % MOTION_WIN][i];
        /* A person moves in both halves; a single jump is in one of them only */
        float a = spread(x, half), b = spread(x + half, w->count - half);
        out[i] = a < b ? a : b;
    }
}

/* Where subcarrier k (-26..26) sits in a reading. A 64-entry reading holds 0..31 and then -32..-1; others are in order. */
int motion_place(int sc, int k)
{
    if (sc == 64) return k < 0 ? k + 64 : k;
    int i = k + sc / 2;
    return i < 0 || i >= sc ? -1 : i;
}

bool motion_window_spectrum(const motion_window_t *w, float amp[MOTION_TONES], float dev[MOTION_TONES])
{
    if (w->count < MOTION_WIN / 2) return false;
    for (int t = 0; t < MOTION_TONES; t++) {
        int i = motion_place(w->sc, t - MOTION_TONES / 2);
        float s = 0, q = 0, recent = 0;
        amp[t] = dev[t] = 0;
        if (i < 0) continue;
        for (int n = 0; n < w->count; n++) {
            float v = w->ring[(w->head + MOTION_WIN - 1 - n) % MOTION_WIN][i];
            s += v;
            if (n < 8) recent += v;
        }
        s /= (float)w->count;
        for (int n = 0; n < w->count; n++) { float d = w->ring[n][i] - s; q += d * d; }
        amp[t] = recent / 8.f;
        dev[t] = sqrtf(q / (float)w->count);
    }
    /* The centre and any empty subcarrier take the value between their neighbours */
    for (int t = 1; t < MOTION_TONES - 1; t++) {
        if (amp[t] > 0.02f) continue;
        amp[t] = (amp[t - 1] + amp[t + 1]) / 2.f;
        dev[t] = (dev[t - 1] + dev[t + 1]) / 2.f;
    }
    return true;
}

void motion_cal_begin(motion_cal_t *c) { c->n = 0; }

void motion_cal_add(motion_cal_t *c, float score, const float level[MOTION_LEVELS])
{
    if (score < 0 || c->n >= MOTION_CAL_MAX) return;
    for (int i = 0; i < MOTION_LEVELS; i++) c->level[i][c->n] = level[i];
    c->score[c->n++] = score;
}

/* Sorts x. Returns whether something moved meanwhile. */
static bool baseline(float *x, int n, motion_baseline_t *out)
{
    qsort(x, (size_t)n, sizeof(float), cmp_float);
    float q25 = x[n / 4], q50 = x[n / 2], q90 = x[n * 9 / 10];
    bool noisy = q90 > 1.8f * q25;
    /* When something moved, only the calmest quarter tells what the empty room looks like */
    float base = noisy ? q25 : q50;
    float dev[MOTION_CAL_MAX];
    int m = noisy ? n / 4 + 1 : n;
    for (int i = 0; i < m; i++) dev[i] = fabsf(x[i] - base);
    qsort(dev, (size_t)m, sizeof(float), cmp_float);
    out->base = base;
    out->sigma = 1.4826f * dev[m / 2];
    if (out->sigma < 0.04f * base) out->sigma = 0.04f * base;
    return noisy;
}

motion_cal_result_t motion_cal_end(motion_cal_t *c, motion_baseline_t *out, motion_level_baseline_t *level)
{
    if (c->n < 20) return CAL_NO_DATA;
    bool noisy = baseline(c->score, c->n, out);
    level->which = -1;
    bool restless = false;
    float best = 0.12f; /* a strength that wobbles more than this by itself says nothing about people */
    for (int i = 0; i < MOTION_LEVELS; i++) {
        /* RSSI comes in whole dB: a value that never changed is not a perfectly steady one */
        const float FLOOR[MOTION_LEVELS] = {0.012f, 0.035f};
        motion_baseline_t b;
        baseline(c->level[i], c->n, &b);
        float loud = c->level[i][c->n * 95 / 100]; /* sorted by now */
        if (b.base < FLOOR[i]) b.base = FLOOR[i];
        if (b.sigma < 0.1f * b.base) b.sigma = 0.1f * b.base;
        /* Restless now and then: somebody moved, or the router does something of its own. Neither is a quiet room */
        if (!noisy && loud > b.base + 6.f * b.sigma + 0.4f * b.base) { restless = true; continue; }
        if (b.base < best) { best = b.base; level->which = i; level->b = b; }
    }
    return noisy || (restless && level->which < 0) ? CAL_NOISY : CAL_OK;
}

void motion_detector_init(motion_detector_t *d, motion_baseline_t b, motion_level_baseline_t level, int sensitivity)
{
    memset(d, 0, sizeof(*d));
    d->b = b;
    d->lb = level;
    d->sensitivity = sensitivity < 1 ? 1 : sensitivity > 10 ? 10 : sensitivity;
}

static float threshold(const motion_baseline_t *b, int sensitivity)
{
    /* Two margins, whichever is larger: one from how restless the empty room is, one as a share of its level */
    float by_noise = (13.f - (float)sensitivity) * b->sigma;
    float by_level = (1.1f - 0.09f * (float)sensitivity) * b->base;
    return b->base + (by_noise > by_level ? by_noise : by_level);
}

float motion_threshold(const motion_detector_t *d) { return threshold(&d->b, d->sensitivity); }

/* Follows slow changes such as temperature or a moved chair, never motion */
static void follow(motion_baseline_t *b, float score, int dt_ms) { b->base += (score - b->base) * (float)dt_ms / DRIFT_MS; }

bool motion_detector_step(motion_detector_t *d, float score, const float level[MOTION_LEVELS], int dt_ms)
{
    if (score < 0 || d->b.base <= 0) {
        d->level = 0;
        return d->active;
    }
    float rel = (score - d->b.base) / (threshold(&d->b, d->sensitivity) - d->b.base), rel2 = 0;
    bool two = d->lb.which >= 0 && d->lb.which < MOTION_LEVELS && level[d->lb.which] >= 0 && d->lb.b.base > 0;
    if (two) rel2 = (level[d->lb.which] - d->lb.b.base) / (threshold(&d->lb.b, d->sensitivity) - d->lb.b.base);

    /* Three of the last four evaluations must agree, in the shape of the signal or in its strength */
    d->above = ((d->above << 1) | (rel >= 1.f)) & 0xF;
    d->above_level = ((d->above_level << 1) | (rel2 >= 1.f)) & 0xF;
    bool hit = __builtin_popcount((unsigned)d->above) >= 3 || __builtin_popcount((unsigned)d->above_level) >= 3;
    float most = rel > rel2 ? rel : rel2;
    int l = (int)lroundf(most * MOTION_TRIGGER);
    d->level = l < 0 ? 0 : l > 100 ? 100 : l;

    if (!d->active) {
        if (hit) {
            d->active = true;
            d->quiet_ms = 0;
        } else if (most < 0.5f) {
            follow(&d->b, score, dt_ms);
            if (two) follow(&d->lb.b, level[d->lb.which], dt_ms);
        }
    } else {
        d->quiet_ms = most < 0.6f ? d->quiet_ms + dt_ms : 0;
        if (d->quiet_ms >= HOLD_MS) {
            d->active = false;
            d->above = d->above_level = 0;
        }
    }
    return d->active;
}
