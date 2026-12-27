# Prowler

A motion sensor made of Wi-Fi. A small ESP32 board listens to how the router's signal bounces around the room and notices when something moves. No camera, no microphone.

| Part | Folder | What it does |
|---|---|---|
| Firmware | `firmware/` | Detects movement, keeps history, runs the Telegram bot, answers the app |
| Android app | `app/` | Live view, history, settings, widget, Quick Settings tile |
| Flasher page | `flasher/` | Puts the firmware on the board and sets up Wi-Fi, Telegram and the app key |

Boards: OUI-SPY (XIAO ESP32-S3 with buzzer), bare XIAO ESP32-S3, XIAO ESP32-C5. The C5 build compiles but its detection has not been tried on a board.

## Get it

Every push builds everything. Open **Actions**, the latest green **Build Prowler**, and download:

- `prowler-flasher`: one web page with the firmware inside. Open it in Chrome or Edge on a computer.
- `Prowler-apk`: the Android app.

To keep updating the app without uninstalling it, add the secrets `KEYSTORE_B64` and `KEYSTORE_PASSWORD` (the same as in Tracer and Watcher) under Settings, Secrets and variables, Actions.

## Set up

1. Make a new bot in Telegram with @BotFather. Do not reuse a token that runs somewhere else.
2. Open the flasher page, tab **Flash**: hold BOOT, plug in the board, release BOOT, Connect, Flash. This replaces what is on the board.
3. Press RESET, tab **Set up**: Connect, enter the Wi-Fi (2.4 GHz) and the bot token, Save.
4. Send the six digits to the bot. That chat now owns the sensor.
5. In the app, on the same Wi-Fi, choose the sensor and type the 16-character key.
6. Put the board 3 to 8 metres from the router, with the space to watch between them. Leave the room and calibrate.

On the OUI-SPY, **Signal beeps** (in the app and the bot) helps to find a good place: carry the board around, and the buzzer speeds up as the router gets closer. While the guard is on, movement beeps too, faster when it is stronger.

Open **Space** in the app to see the room in 3D. When the sensor notices somebody, a figure shows what they do: still, small movements, walking or moving fast, with the least speed that fits and, when it is quiet enough, an estimate of the breathing rate. Below it are the speed of the movement over the last half minute, how well each part of the room is seen, where the sensor would see most, and the signal on every subcarrier.

**Signs of life** says when movement and breathing were last noticed. There is no heart rate: a beat moves the chest by a fraction of a millimetre, and one sensor cannot tell it from noise.

It is a stick figure. Somebody who is still is drawn lying, sitting or standing, as you choose for the room: one sensor cannot tell a posture.

The figure stands in the middle of a ring. It does not show where the person is: with one sensor the strength of the echo says nothing useful about that (in simulated rooms it is no better than always guessing the middle).

The board learns the room by itself after its first connection. Calibrate again after moving the board, the router or large furniture.

## What it can and cannot do

- It sees movement, how long, how strong and roughly how fast. It cannot tell who, how many, or where in the room.
- Someone who stays still is only noticed if their breathing shows, after about 20 quiet seconds, and often not. "Nobody noticed" does not mean that nobody is there.
- Speed and breathing are estimates and not for medical use. A slow fan can look like breathing.
- Signals pass through walls, so a neighbour close to the wall may show up. Lower the sensitivity.
- Fans, curtains, robot vacuums and pets can set it off. Expect false alarms; do not use it as the only alarm.
- Tell the people you live with that it is there.

## Privacy

- The sensor talks to Telegram, a time server and the phone on the same Wi-Fi. There is no other server.
- The app talks to the sensor only. Requests and answers are signed ([docs/API.md](docs/API.md)) but not encrypted: someone on your Wi-Fi could read them, not forge them.
- The Wi-Fi password and the bot token are stored on the board unencrypted. If the board is lost, revoke the token in @BotFather and change the Wi-Fi password.
- Whether somebody is there, moves or breathes is personal. Only the owner of the bot and phones with the key can see it.
- Whoever plugs the board into a computer can read the app key. Hold BOOT for 10 seconds to erase everything.

## Tests

`make -C tests/host` runs the detector and the estimates of activity, speed and breathing on simulated rooms with walls, a router that changes its power, and people who walk, hurry, sit or move an arm. `gradle testDebugUnitTest` checks the app's protocol. The workflow **Try the app** uses the app in an emulator with a pretend sensor. None of these replace a real room.

(c) 2026 g4ls corp. Fonts under the SIL Open Font License (`licenses/`).
