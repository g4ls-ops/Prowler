# Changelog

## App 1.0.2

- A normal walk no longer shows as moving fast: the limit is higher, the speed has to last, and **Your normal walk** on the Space page learns the owner's pace. The firmware uses the higher limit too, for the bot (1.0.2, optional).
- **Debug log** in Settings: a guided test of two minutes, or a free recording, in a file to share. It holds no key, bot, network name or address.
- Walking and moving fast look clearly different: somebody fast is amber, leans forward and leaves streaks.

## App 1.0.1

- The person is a stick figure. Somebody who is still lies on a bed, sits or stands, as chosen on the Space page. The firmware stays at 1.0.

## 1.0

The first release. Test builds before it were numbered 1.0.0 to 1.1.1; the numbers start over here.

**Sensor**

- Detects movement from Wi-Fi CSI. Besides the shape of the signal it now watches its strength, corrected for the gain of the receiver, because somebody close to the line between router and sensor changes only that. A router that changes its power does not set it off.
- Estimates what somebody does (still, small movements, walking, fast), the least speed that fits, and the breathing rate of somebody who stays still.
- Calibration, 200 movements of history, Telegram bot, signed local interface, setup over USB. After an update from a test build the sensor learns the room again by itself.
- Readings come from the confirmation of tiny packets, then DNS, then a few pings, so routers do not take the sensor for an attack.
- OUI-SPY buzzer: beeps that speed up near the router, and with stronger movement while the guard is on.
- Boards: OUI-SPY, XIAO ESP32-S3, XIAO ESP32-C5.

**App**

- Space page: the room in 3D with a figure that shows what the sensor notices, the speed of the movement over half a minute, breathing, a floor plan to drag router and sensor on, a search for the best spot, and the signal on all 53 subcarriers.
- Live view, 7-day history, sensor settings, widget, Quick Settings tile, optional alerts from the phone. English and Indonesian, in the Tracer and Watcher design with a red theme.
- Says why it cannot reach a sensor: no Wi-Fi, another network, or a router that keeps devices apart. Also works when the phone is the hotspot.

**Flasher page**

- Works offline, keeps Wi-Fi, Telegram and other settings when it updates a sensor, and can check whether other devices reach it.
