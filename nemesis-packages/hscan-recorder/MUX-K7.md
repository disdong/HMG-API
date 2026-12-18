# hscan_mux on a Kia K7 (YGPE.KOR, 260902): what the raw stream holds

From one 14-minute capture (0.2.2, `raw-*.bin`, one drive up to ~90 km/h), matched
against the getters recorded at the same time. **One car, one drive: candidates, not
a verified map.**

## The stream

`@hscan_mux` sends fixed 264-byte packets. Header `ff0b8e018bc70100c7` (9 bytes), then a
count byte, a 0 byte, then `count` entries of `[slot][length][data: length bytes]`
(length 1–8, the CAN data length). `tools/muxparse.py` reads it. 127 slots (0–126):
hscand's own message table, not CAN ids. Each slot about 11.5 times a second; slots
90 and 118 about 100 times a second.

## Found

| What | Where | Scale | Evidence |
|---|---|---|---|
| Speed | slot 121 byte 0 (and byte 5) | km/h, ~0.5 steps | 0.997 correlation with `getCarSpeed` |
| Accelerator pedal | slot 112 bytes 4–5 | | 0.93 with `getAccelPdlVal` |
| Brake pressure | slot 48 bytes 3–4 (LE) | | 0.85 with `getCylPrsrVal` |
| **Engine RPM** | slot 32 bytes 2–3, little-endian (also slots 44, 97) | ×0.25 rpm | idle 650–870, up to ~4400; follows pedal and speed. Same layout as EMS11 `N` in the public Hyundai/Kia DBC |
| **Coolant temperature** (likely) | slot 38 byte 4 | ×0.75 − 48 °C | 39 → 84 °C over the drive: fast rise idling, then levelling |
| **Transmission fluid or engine oil temperature** (likely) | slot 94 byte 4 | − 40 °C | 37 → 75 °C, rising slower than coolant. Slot 94 also has a turbine-speed-like field (bytes 5–6) |
| **Gear** | slot 95 byte 1, low 4 bits (high 4 bits: a rolling counter) | 1–6 moving | km/h per 1000 rpm by value: 1: 7.3, 2: 12.7, 3: 18.5, 4: 29.0, 5: 34.1, 6: 42.0. 0 and 14 while stopped (P/N/R: not told apart yet) |

Not found: battery voltage, tyre pressures (`getTpmsPress` is empty too).
