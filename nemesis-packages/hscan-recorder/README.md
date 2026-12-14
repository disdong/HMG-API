# hscan 기록기 (NEMESIS package `hscan.recorder`)

Reads the head unit's telematics CAN service (`tm_hscan_service`, getters only) and records
the values to files that go to a USB stick. Made for a 2020 Kia K7 Premier (Korean Kia
260902, `YGPE.KOR.`); `os=` lets NEMESIS install it on `YGPE.KOR.*` and `YGPEHEV.KOR.*`.
**Not run on a car yet**: only the off-car tests below.

It's a plain NEMESIS package, not an HMG-API mod: nothing in `/system` changes and no
hooks, so it doesn't depend on HMG-API or its hook map for the car, and NEMESIS installs,
updates and removes it as a whole.

| Part | What |
|---|---|
| `svc/rec.sh` | NEMESIS service `hscan.recorder/rec` (root, `mode=restart`): waits for Android and the app, then runs `kr.hscan.recorder.Daemon` from the app's APK with `app_process`. Its output is in NEMESIS Manager › Logs. |
| `Daemon` | the recorder: hscan through `Recorder`/`Hscan` (`SafeFilter` decides what may be called, `Values` hides personal-looking values), files in `/data/nemesis/state/hscan.recorder/out`, copies to `<stick>/HscanRecorder` (each copy compared, then the original deleted), 400 MB cap, stops recording under 300 MB free, `daemon.log` (512 KB, one old copy). Answers the app on `@hscan_recorder` (`Proto`), only for the app's uid, root, system and shell. |
| `MainActivity` | the screen: service, hscan, recording and USB state, values (watched names first: rpm, oil, coolant, temperature, gear, tyre, voltage...), the service's log, files waiting, buttons and settings. Keeps no data. |
| `scripts/` | `pre.sh`: refuses while the old HMG-API mod `hscan-recorder` is installed (same app); removes an installed app (each build has its own key); installs the app from `/data/local/tmp` with `sys.boot_completed` 0 for the call (Battery Watchdog's workaround). `preun.sh`/`postun.sh`: nothing on an update (new package staged, not run by an uninstall); on an uninstall, finished files go to a stick if one is in, then everything goes except recordings that never reached a stick. |

Build: `ANDROID_HOME=... ./build.sh [out dir]` (CI: `.github/workflows/hscan-recorder-nemesis.yml`,
artifact `hscan-recorder-nemesis-usb`). Tests: `./test.sh` (javac + sh; `HSR_SH=mksh` runs
the script test with the head unit's shell).
