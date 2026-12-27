# Local interface

HTTP on port 80, announced over mDNS as `_prowler._tcp` with the name `prowler-<ID>`.

## Signing

`GET /api/hello` needs no signature and gives `id`, `version` and `boot`, a number that is new at every start.

Every other request carries:

- `X-Prowler-N`: a whole number, higher than in any request since the sensor started. The app uses the time in milliseconds.
- `X-Prowler-S`: HMAC-SHA256 in hex, with the 16-character app key, over `boot \n METHOD \n path with query \n N \n body`.

The answer has its own `X-Prowler-S` over `boot \n answer \n path with query \n N \n body`, so the app knows it came from the sensor and belongs to this request.

`401` with a new `boot`: the sensor restarted, sign again. `401` with the same `boot`: wrong key. `409`: the number was too low.

## Requests

| Request | Answer |
|---|---|
| `GET /api/status` | State, signal, settings, and `trace`: the levels of the last ten seconds, four a second. 50 is the threshold. `ticks` counts levels since the start. `activity`: 0 nobody noticed, 1 still but breathing, 2 small movements, 3 walking, 4 fast. `breaths` a minute (0 = none found), `echo` in thousandths of the signal, `speed` in cm/s (at least). All four are estimates. |
| `GET /api/events?since=N` | Up to 60 movements after number N, oldest first: `[number, start, seconds, peak, armed]`. `more` says whether to ask again. |
| `GET /api/spectrum?since=T` | Up to 12 rows newer than tick T, four a second: strength (`amp`, 80 = average) and wobble (`dev`, thousandths) of the 53 subcarriers around `mhz`, lowest first, 312.5 kHz apart, as hex bytes, and `fast`: how fast the echo changes, 32 steps of 0.5 Hz, six steps per decibel over the quiet room. `debug` holds the numbers behind the verdicts, in the order of `get_spectrum` in `firmware/main/api.c`. Rows are made while somebody asks at least every five seconds, so the first answer is empty. |
| `POST /api/command` | Runs `{"cmd": ...}` and answers with the status. |

Commands: `arm` (`delay`), `disarm`, `snooze` (`seconds`), `calibrate` (`delay`), `sensitivity` (`value` 1 to 10), `sound` (`on`), `summary` (`on`), `find`, `track` (`seconds`: beeps that speed up with the router's signal), `clear`.

## USB

One JSON object per line at any speed over the USB-C port. Answers start with `@P `. Commands: `hello`, `scan`, `config` (`ssid`, `pass`, `token`, `tz`), `unpair`, `newkey`, `reset`, and all commands above.
