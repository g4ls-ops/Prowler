/*
 * Local HTTP interface for the phone app. See docs/API.md.
 * Every request except /api/hello is signed with the app key, and so is every answer.
 */
#pragma once
void api_start(void);
/** Requests that reached the sensor since it started. */
#include <stdint.h>
uint32_t api_requests(void);
/** One command, shared by the app and the USB console. Returns false when it is unknown. */
#include <stdbool.h>
#include "cJSON.h"
bool api_command(const char *cmd, const cJSON *args);
cJSON *api_status(void);
