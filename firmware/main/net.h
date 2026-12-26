/* Wi-Fi, clock and local name. */
#pragma once
#include <stdbool.h>
#include <stdint.h>

void net_start(void);
void net_reconnect(void); /* after new settings */
bool net_online(void);
/** Router the board is on: its address, channel and signal. False when offline. */
bool net_ap(uint8_t bssid[6], uint8_t *channel, int8_t *rssi);
uint32_t net_gateway(void); /* IPv4, network order */
void net_ip(char out[16]);
const char *net_id(void);     /* last four letters of the MAC address */
const char *net_error(void);  /* why it is offline, empty when unknown */
/** Seconds the last outage lasted; reading it resets it. */
uint32_t net_take_outage(void);
