#include "motion.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#define HOLD_MS 4000      /* motion ends after this much quiet */
#define DRIFT_MS 300000.f /* how slowly the baseline follows the room */

void motion_window_reset(motion_window_t *w) { memset(w, 0, sizeof(*w)); }

static float median3(float a, float b, float c)
{
    if (a > b) { float t = a; a = b; b = t; }
    if (b > c) b = c;
    return a > b ? a : b;
}

bool motion_window_add(motion_window_t *w, const int8_t *iq, size_t len, size_t skip)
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

/* Where subcarrier k (-26..26) sits in a reading. A 64-entry reading holds 0..31 and then -32..-1; others are in order. */
static int place(int sc, int k)
{
    if (sc == 64) return k < 0 ? k + 64 : k;
    int i = k + sc / 2;
    return i < 0 || i >= sc ? -1 : i;
}

bool motion_window_spectrum(const motion_window_t *w, float amp[MOTION_TONES], float dev[MOTION_TONES])
{
    if (w->count < MOTION_WIN / 2) return false;
    for (int t = 0; t < MOTION_TONES; t++) {
        int i = place(w->sc, t - MOTION_TONES / 2);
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

void motion_cal_add(motion_cal_t *c, float score)
{
    if (score >= 0 && c->n < MOTION_CAL_MAX) c->score[c->n++] = score;
}

motion_cal_result_t motion_cal_end(motion_cal_t *c, motion_baseline_t *out)
{
    if (c->n < 20) return CAL_NO_DATA;
    qsort(c->score, (size_t)c->n, sizeof(float), cmp_float);
    float q25 = c->score[c->n / 4], q50 = c->score[c->n / 2], q90 = c->score[c->n * 9 / 10];
    bool noisy = q90 > 1.8f * q25;
    /* When something moved, only the calmest quarter tells what the empty room looks like */
    float base = noisy ? q25 : q50;
    float dev[MOTION_CAL_MAX];
    int m = noisy ? c->n / 4 + 1 : c->n;
    for (int i = 0; i < m; i++) dev[i] = fabsf(c->score[i] - base);
    qsort(dev, (size_t)m, sizeof(float), cmp_float);
    out->base = base;
    out->sigma = 1.4826f * dev[m / 2];
    if (out->sigma < 0.04f * base) out->sigma = 0.04f * base;
    return noisy ? CAL_NOISY : CAL_OK;
}

void motion_detector_init(motion_detector_t *d, motion_baseline_t b, int sensitivity)
{
    memset(d, 0, sizeof(*d));
    d->b = b;
    d->sensitivity = sensitivity < 1 ? 1 : sensitivity > 10 ? 10 : sensitivity;
}

float motion_threshold(const motion_detector_t *d)
{
    /* Two margins, whichever is larger: one from how restless the empty room is, one as a share of its level */
    float by_noise = (13.f - (float)d->sensitivity) * d->b.sigma;
    float by_level = (1.1f - 0.09f * (float)d->sensitivity) * d->b.base;
    return d->b.base + (by_noise > by_level ? by_noise : by_level);
}

bool motion_detector_step(motion_detector_t *d, float score, int dt_ms)
{
    if (score < 0 || d->b.base <= 0) {
        d->level = 0;
        return d->active;
    }
    float thr = motion_threshold(d);
    float rel = (score - d->b.base) / (thr - d->b.base);
    int level = (int)lroundf(rel * MOTION_TRIGGER);
    d->level = level < 0 ? 0 : level > 100 ? 100 : level;

    /* Three of the last four evaluations must agree */
    d->above = ((d->above << 1) | (rel >= 1.f)) & 0xF;
    int hits = __builtin_popcount((unsigned)d->above);

    if (!d->active) {
        if (hits >= 3) {
            d->active = true;
            d->quiet_ms = 0;
        } else if (rel < 0.5f) {
            /* Follow slow changes such as temperature or a moved chair, never motion */
            float k = (float)dt_ms / DRIFT_MS;
            d->b.base += (score - d->b.base) * k;
        }
    } else {
        d->quiet_ms = rel < 0.6f ? d->quiet_ms + dt_ms : 0;
        if (d->quiet_ms >= HOLD_MS) {
            d->active = false;
            d->above = 0;
        }
    }
    return d->active;
}
