# Changelog

## 1.1.1

- The sensor no longer floods the router with pings, which some routers (TP-Link) take for an attack and answer by blocking it. Readings now come from the confirmation of tiny packets, then DNS, then a few pings.
- The app says why it cannot reach a sensor: no Wi-Fi, another network, or a router that keeps devices apart. It also works when the phone is the hotspot.
- The flasher page can check whether other devices reach the sensor.

## 1.1.0

- Space page: the room in 3D with router, sensor and the zone the signal sees, a floor plan to drag them on, and a search for the best spot.
- Frequencies: ten seconds of signal strength on all 53 subcarriers, live from the sensor (needs firmware 1.1.0).
- The flasher keeps Wi-Fi, Telegram and calibration when it updates a sensor.

## 1.0.0

First version.

- Firmware for the OUI-SPY, XIAO ESP32-S3 and XIAO ESP32-C5: movement detection from Wi-Fi CSI, calibration, 200 movements of history, Telegram bot, signed local interface, setup over USB.
- OUI-SPY buzzer: beeps that speed up near the router, and with stronger movement while the guard is on.
- Android app in the Tracer and Watcher design with a red theme: live view, 7-day history, sensor settings, widget, Quick Settings tile, optional alerts from the phone. English and Indonesian.
- Offline flasher page with setup.
