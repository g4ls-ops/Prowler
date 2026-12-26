/* What the sensor saw: the last movements, and minutes of movement per hour for a week. */
#pragma once
#include <stdbool.h>
#include <stdint.h>
#include <time.h>

#define HIST_EVENTS 200
#define HIST_HOURS 168

typedef struct {
    uint32_t seq;
    uint32_t start;    /* seconds since 1970 */
    uint16_t secs;
    uint8_t peak;      /* 0..100 */
    uint8_t flags;     /* 1 = armed at the time */
} hist_event_t;

void history_start(void);
bool history_clock_ok(void);
void history_add(uint32_t start, uint32_t secs, uint8_t peak, bool armed);
/** Up to max events with seq > since, oldest first. */
int history_since(uint32_t since, hist_event_t *out, int max);
/** The newest event, false if there is none. */
bool history_last(hist_event_t *out);
/** Seconds of movement in each hour; index 0 is the hour of `now`, index 1 the one before it. */
void history_hours(uint32_t now, uint16_t out[HIST_HOURS]);
/** Movements and seconds since local midnight, days_ago back. */
void history_day(uint32_t now, int days_ago, int *count, int *secs);
void history_clear(void);
/** Writes to flash what changed, at most once a minute unless forced. */
void history_flush(bool force);
