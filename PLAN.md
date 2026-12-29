# FieldTick: plan and implementation notes

**Working name:** *FieldTick*.
**What it is:** an Android phone app and a Wear OS companion for hands-free radiation prospecting with supported detectors carried on a stick. RadiaCode was the original reference detector; the app now has a vendor-neutral driver layer and multi-transport support.

**Status:** implementation notes updated 2026-12-26. Sections 1–15 retain the original RadiaCode research and design context; §9 and §17 describe the current architecture and implementation, §16 is historical Phase 0 progress. The original answers are retained for context and do not limit supported hardware.

---

## 0. TL;DR

- **For RadiaCode BLE, the phone is the only Bluetooth client.** The device effectively accepts only one BLE connection. The phone owns it in a foreground service and relays data to the watch and the earbuds; RadiaCode USB bulk is also available on the phone.
- **Ticks are synthesized when a driver does not provide pulses.** The RadiaCode does not stream individual pulses over BLE, only rates about twice a second. Ticks are generated from the count data. If per-interval raw counts are available, the app plays exactly that many ticks per interval; otherwise it falls back to a Poisson process driven by the rate. Other drivers can provide exact interval counts or pulse events, and audio input can count pulses directly. Several audio modes better suited to prospecting are added on top, the most important being a variometer-style *hotter/colder* tone.
- **Disconnect is safety-critical.** The detector is out of sight, so a silent disconnect looks exactly like "all clear". A data watchdog raises a loud spoken alarm and a watch vibration when data stops.
- **UI** uses Compose Material 3 **1.5.0**, where `MaterialExpressiveTheme` and `MotionScheme.expressive()` are stable. The watch uses Wear Compose Material3 **1.7.x** plus Tiles and ProtoLayout Material3.
- **Build order:** protocol spike + simulator → reliable live MVP + audio + alarms → watch → map and finds → spectrum and isotope hints → polish.

---

## 1. Facts established so far (research, 2026-12-23)

### 1.1 RadiaCode protocol

Source: `cdump/radiacode`, MIT. Re-verify everything in Phase 0.

**GATT**
| Item | UUID |
|---|---|
| Service | `e63215e5-7003-49d8-96b0-b024798fb901` |
| Write characteristic (write without response, 18-byte chunks) | `e63215e6-7003-49d8-96b0-b024798fb901` |
| Notify characteristic | `e63215e7-7003-49d8-96b0-b024798fb901` |

**Framing**
- Request: `u32le len` + `[u16 cmd][u8 0][u8 seq]` + args.
- `seq` = `0x80 + (n % 32)`.
- Response: the first notification starts with `u32le L`. Keep reading notifications until `4 + L` bytes have arrived. The response echoes the 4-byte header, which is used to match it to its request.
- Requests are strictly serialized.

**Handshake**
1. `SET_EXCHANGE (0x0007)` with args `01 ff 12 ff`.
2. `SET_TIME (0x0A04)`.
3. Write `DEVICE_TIME (0x0504) = 0`.
4. Set `base_time = now + 128 s`. DATA_BUF timestamps are offsets from this.
5. `GET_VERSION (0x000A)`. Firmware must be **≥ 4.8**.
6. Read `VS.CONFIGURATION`, a cp1251 text block, and take `SpecFormatVersion` from it.

**Live data**
- Live data is read with `RD_VIRT_STRING (0x0826)` on `VS.DATA_BUF (0x100)`. It returns a stream of records with sequence numbers.
- Record types:
  - `RealTimeData`: count rate (cps), dose rate, and the error percentage for each.
  - `RareData`: accumulated dose, temperature, battery %.
  - `DoseRateDB`.
  - `Event`: the device's own alarms, low battery, dose reset, and so on.
- The device updates roughly **2 Hz**.
- **No per-pulse events** are exposed.
- `RealTimeData.count_rate` is **filtered on the device** (`CPS_FILTER 0x8005`), so it lags. Unfiltered and count-bearing records exist in the decoder: `RawData` (gid 1), `RawCountRate` (gid 8) and `DoseRateDB.count` (gid 2). Phase 0 logs which ones actually arrive and how often.
- Dose rate arrives in **device protocol units**, probably µR/h-based. The conversion to µSv/h must be confirmed against the detector's own screen.

**Spectrum**
- Spectrum is `VS.SPECTRUM (0x200)`, or `SPEC_ACCUM 0x205` / `SPEC_DIFF 0x206`.
- Payload: duration, calibration `a0 a1 a2` (keV = a0 + a1·ch + a2·ch²), then counts.
- Counts are either raw `u32` values or format v1, which is delta- and RLE-encoded.

**Device settings** are virtual registers written with `WR_VIRT_SFR (0x0825)`:
- Device alarm thresholds: dose rate, count rate (stored per 10 s) and dose.
- Sound and vibration on/off plus event masks.
- Display brightness, auto-off and orientation.
- Dose reset and spectrum reset.
- `PLAY_SIGNAL (0x05E1)`, the **locator beep**.
- Energy calibration.

### 1.2 Single connection

The official knowledge base, Home Assistant integration and community apps all agree: while one client is connected, others cannot connect, and the device may stop advertising. Consequences:
- The phone and the watch cannot both connect directly at the same time.
- The official RadiaCode app must be disconnected while ours is connected.

### 1.3 Reference projects

| Project | Status | Use |
|---|---|---|
| `cdump/radiacode` (Python) | MIT | Protocol reference |
| `mkgeiger/RadiaCode` (Arduino) | MIT | Protocol reference |
| `bsharper/radiacode.js` | MIT | Protocol reference |
| `darkmatter2222/Open-RadiaCode-Android` | **No license** | Read for ideas, **don't copy code** |
| `ngxyzaudax/radiacode-wearos` | **No license** | Read for ideas, **don't copy code** |

### 1.4 Platform versions

- **Phone UI:** Compose Material3 **1.5.0** stable.
  - Stable expressive APIs: `MaterialExpressiveTheme`, `MotionScheme.expressive()`, `ButtonGroup`, `FloatingToolbar`, `SplitButton`, `FloatingActionButtonMenu`, wavy progress indicators, flexible app bars.
  - Still experimental (opt-in): `LoadingIndicator` and `MaterialShapes`.
- **Watch UI:** Wear Compose Material3 **1.7.2** stable; 1.8.0-beta01 is out. Includes `EdgeButton`, `TransformingLazyColumn` and `ArcProgressIndicator`.
- **Tiles:** Tiles **1.6.2** and ProtoLayout Material3 **1.4.2**. Wear Widgets on Glance are still alpha, so skip them for now.
- **Android:** the current release is Android 17 (API 37). Play requires apps to target ≥ 36; Wear apps ≥ 35.
- **Live Updates** (Android 16+) give a status-bar chip, for example "142 cps". Google's policy forbids using them for alerts, so:
  - the Live Update is used for the survey session only;
  - alarms go through a separate high-importance notification channel.
- **Watch ongoing indicator:** Wear OS 7 uses Live Updates. Older watches need the Ongoing Activity API.
- **Charts:** Vico **3.4.0**, plus custom Canvas drawing for the high-rate strip chart and the spectrum.

---

## 2. What you asked for → how it's delivered

| Requirement | Delivery |
|---|---|
| Reliable connection | Foreground service + CompanionDeviceManager + strict GATT queue + backoff reconnect + data watchdog. See §4. |
| Nice graphs | Live strip chart with error band and threshold bands; history charts; spectrum. See §8. |
| Ticks in BT earbuds | Low-latency synthesized Poisson ticks over a continuously open audio stream. See §5. |
| Alarm and value TTS | Alarm engine + speech: periodic, on change, on request. See §5 and §6. |
| Wear OS app with vibration | Phone relays over the Data Layer. The watch gets a distinct haptic per alarm, a live screen, a Tile, a complication and an ongoing indicator. See §7. |
| Material 3 Expressive | `MaterialExpressiveTheme`, expressive motion, shape morphing by radiation level. See §8. |

---

## 3. Improvements I'm proposing (beyond the brief)

**Hands-free and safety**
1. **Connection-lost alarm and watchdog**, warning after 5 s and alarming after 15 s with no data. Includes a spoken countdown of reconnect attempts.
2. **"Find my detector"**:
   - one tap triggers the RadiaCode's own locator beep (`PLAY_SIGNAL`);
   - the app also records the **last-known GPS position** where data stopped.

   For when the detector falls off the stick in tall grass.
3. **Earbud tap → speak the current reading.** This uses a MediaSession to capture the play/pause button. The trade-off with music is covered in Q16.
4. **Watch tap or crown actions:** announce, mute or unmute, mark a find, acknowledge an alarm.
5. **Device alarms mirrored.** The RadiaCode's own `Event` records (dose rate, dose, temperature, battery alarms) are re-raised in the earbuds and on the watch.
6. **Low battery warnings** for both the detector and the phone, spoken while there's still time to head back.

**Prospecting-specific signal processing**

7. **Background capture.** "Set background" records a 60 s average. After that, everything is shown as **×background** and **σ above background**.
8. **Significance-based "hotspot" alert.** It fires when counts over a sliding window exceed background by k·σ (Poisson statistics). This finds real anomalies, not noise spikes, and works at any absolute level.
9. **Variometer or pitch audio mode.** A tone or beep rate rises with σ above background. Sweeping the stick becomes "hotter/colder" by ear, the same principle as a metal detector or a paragliding vario. This is better than raw ticks at a high background.
10. **Silent-until-interesting mode.** Nothing plays until a significant anomaly appears, then a rising chirp. Suited to long walks.
11. **Adaptive smoothing.** Fast response when the change is statistically real, heavy smoothing otherwise, similar to how good Geiger counters behave.
12. **Sample measurement mode.** Hold a rock to the detector and the app counts until the result is statistically settled. It then announces, for example, "Settled: 14 times background, about 2.1 µSv/h at contact" with an uncertainty.
    - **Rock catalogue (Records › Rocks › Catalogue).** The same rock measurements as a photo grid: sort by rock score, net dose rate, × background, date or name; filter by radiation chain (U / Th / K / mixed / other / unknown, from the stored indicative spectrum hint), site and photo; group by site or chain. Rocks without a photo show the chain glyph and the value with its unit. Select 2 to 4 rocks to compare them side by side (photos, net at contact ± σ, × background, chain hint with confidence, normalised spectra overlay, date, place, notes); a rock counts as significantly lower only beyond 2σ of combined uncertainty (plus 15 % calibration allowance across detector models), otherwise it is "too close to call". A **mineral sheet** PDF (one A4 / Letter page per rock, or a grid of cut-out cards) carries photo, values with uncertainty, detector, chain hint, date, place name and the find QR; coordinates are off by default, follow the sharing blur and are never printed for finds from other people. Printing uses the system print dialog; the PDF can be shared or saved.
13. **Spectrum with isotope hints.**
    - Markers for K-40 (1461 keV), U-series (Bi-214 609/1120/1764, Pb-214 352, Ra-226 186) and Th-series (Tl-208 583/2614, Ac-228 911), plus Cs-137 662 and Am-241 59.
    - An experimental **K / U / Th window-ratio** hint to tell uranium from thorium ores. This is clearly labelled as indicative, not lab analysis.

**Mapping and logging**

14. **GPS track colored by dose rate**, plus a **binned heat grid** (about 3–5 m cells) that shows anomalies better than a raw track.
15. **Offline maps**, since there is usually no signal in the field.
16. **Finds and waypoints**: photo, note, peak cps, spectrum snapshot, sample-mode result, and a compass arrow back to the spot.
17. **Session recording** at about 1–2 Hz with export to CSV, GPX, KML and GeoJSON, plus N42 for spectra so they open in InterSpec and BecqMoni.

**Platform polish**

18. **Live Update status-bar chip** showing live cps during a session (Android 16+), a **Quick Settings tile** (connect and mute), and a **home-screen widget**.
19. **Outdoor modes:**
    - sunlight high-contrast theme;
    - glove mode with larger targets and swipe actions;
    - keep-screen-on;
    - landscape layout for a chest or handlebar mount.
20. **Device control from the app:**
    - turn the detector's own clicks off but keep its alarm sound and vibration, using the event masks;
    - display brightness and auto-off;
    - time sync;
    - dose and spectrum reset;
    - push thresholds to the device itself as a backup alarm.
21. **Simulator / demo mode.** Built-in simulators include a byte-level RadiaCode that generates Poisson counts with scriptable hotspots and a byte-level ScintiCore WIM BLE simulator (real GATT service, cached-spectrum model, capability-gated paths). They are essential for development and testing, and handy for showing the app without radioactive rocks.
22. **Diagnostics screen.** Connection event log, RSSI, packet rate, reconnect count and an exportable debug bundle, for when BLE misbehaves in the field.
23. **Optional standalone watch mode, later.** The watch connects directly to the RadiaCode when the phone is left in the car. It reuses the same pure-Kotlin protocol module.

---

## 4. Connection reliability (the core)

**Ownership:** `RadiacodeService` is a foreground service with FGS type `connectedDevice`, plus `location` while GPS tracking is on.
- It is the single owner of the GATT connection.
- Everything else (UI, audio, watch bridge, recorder) subscribes to a `StateFlow`/`SharedFlow` from it.

**Pairing and wake-up:** pair through **CompanionDeviceManager**.
- Association gives permission to start the foreground service from the background and lets the app request `REQUEST_COMPANION_RUN_IN_BACKGROUND` (no battery-optimization kill).
- **Device presence observation** means the system wakes the app when the RadiaCode comes into range, so it auto-connects without opening the app.

**GATT layer**
- One coroutine-driven **operation queue**: connect → discover → enable notifications → handshake. No overlapping GATT ops, ever.
- Connect with `TRANSPORT_LE`. Use `requestConnectionPriority(HIGH)` while surveying and BALANCED when idle.
- **Reconnect:** exponential backoff of 1, 2, 4 and 8 s, capped at 15 s, and never giving up while the session is active.
  - `autoConnect=true` as a background fallback.
  - Explicit `close()` on every failure, and handling of status 133 / 8 / 19 / 22.
- **Protocol resync** on a timeout or sequence mismatch: drain, reset `seq`, re-handshake. No reconnect is needed unless resync fails.
- **Data watchdog** (independent of the GATT state):
  - no `RealTimeData` for 5 s → warning;
  - no data for 15 s → full alarm;
  - forced reconnect.

**Polling**
- `DATA_BUF` every 500 ms.
- `RareData` (battery, temperature, dose) as delivered.
- Spectrum every 5–10 s, only when the spectrum screen is open or a sample measurement is running.

**Release button:** an explicit "Release detector" action disconnects cleanly so the official app can connect.

**OEM hardening**
- A guided battery-optimization exemption flow.
- Detection of Samsung, Xiaomi and similar phones with links to their "don't kill" settings.

**Location caveat:** if CDM presence auto-starts the service in the background, Android forbids adding the `location` FGS type unless background location was granted. So GPS tracking starts from a foreground user action ("Start survey"), or the app requests `ACCESS_BACKGROUND_LOCATION` (optional, explained to the user).

**Library:** a thin own wrapper over `BluetoothGatt`, or the Nordic `ble-ktx` library (battle-tested queueing). See Q38.

---

## 5. Audio engine

**Output path:** one continuously running `AudioTrack` in low-latency PCM streaming mode.
- It writes silence when idle, so Bluetooth earbuds never fall asleep and clip the first tick.
- Attributes: `USAGE_ASSISTANCE_SONIFICATION`, no audio focus, so it **mixes with music**.

**Tick synthesis**
- **Preferred:** if raw per-interval counts are available (verified in Phase 0), play exactly N ticks in each interval, placed at random times within it.
- **Fallback:** every 20 ms, draw the next inter-arrival times from an exponential distribution, using the *unfiltered* rate where available. A Poisson process run on an already smoothed rate adds a second layer of randomness, so this mode is "realistic-sounding", not exact.
- Either way, clicks are sample-accurate, about 1 ms long, each a band-limited burst.
- The σ and hotspot math runs on counts or unfiltered data, never on the filtered display rate.

| Mode | Behaviour |
|---|---|
| **Geiger** | 1 tick per count; automatic **divider** (1 per N) above about 30 cps so it stays readable. |
| **Variometer** | Beep rate and pitch map to σ above background. Hysteresis avoids warbling at background. |
| **Anomaly-only** | Silent until a k·σ anomaly, then a rising chirp. |
| **Mixed** | Soft ticks plus a pitch accent on anomaly. |

**Latency:** Bluetooth A2DP adds roughly 150–250 ms. That doesn't matter for ticks, but sweep speed matters in variometer mode, so the app gives a hint to sweep slower than about 1 m/s. LE Audio earbuds reduce this.

**Speech**
- Android `TextToSpeech` with `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` and **transient may-duck** focus, so music dips and then returns.
- **Phrase design:** short and number-first, for example "zero point two five micro-sieverts, forty cps, rising".
  - Rising or falling is computed from the trend.
  - The user chooses the units spoken.

**Announcement triggers** (each togglable)
- Periodic.
- On a significant change (more than X% or more than kσ from the last announcement).
- On request (earbud tap, watch, phone button).
- On every alarm transition, including "back to normal".

**Alarms:** a distinct earcon followed by speech. Optionally also through the phone speaker at full volume (`USAGE_ALARM`), in case the earbuds are out.

**As built (review 2026-12-23)**
- Ticks use `USAGE_MEDIA`, not `USAGE_ASSISTANCE_SONIFICATION`: the latter is aliased to the ring stream on phones and muted on vibrate/silent.
- Speech queue: an alarm never cuts off a *more severe* alarm that is already speaking; it queues behind it. Severity order: high alarm (`DANGER` level) > link lost > WARNING > NOTICE. One alarm update is spoken most severe first, with at most one "back to normal".
- A TTS engine that fails, hangs in init (15 s) or dies mid-session is re-bound with backoff (2 s, 10 s, 30 s, then every 60 s). `TextToSpeech` never reconnects by itself.
- Periodic readings pause during phone or VoIP calls. Alarms still speak.
- With "alarms on the phone speaker" on and no earbuds, the alarm earcon plays at alarm volume, not at the speaker's media volume.
- Pure code (synth, phrases, scheduler) lives in `:core:audiologic` (JVM), shared with the watch.

---

## 6. Alarm engine

**Inputs**
- The `RealTimeData` stream.
- Rare data.
- Device events.
- Connection state.
- Phone battery.
- GPS state.

**Rules** (each with enable, threshold, hysteresis, minimum duration, cooldown and output mask)

| Rule | Default proposal (see Q18–21) |
|---|---|
| Connection lost | warn 5 s / alarm 15 s |
| Dose rate absolute L1 / L2 / L3 | 1 / 10 / 100 µSv/h (safety ladder) |
| Relative to background | "interesting" ×3, "hot" ×10 |
| Significance hotspot | ≥ 4σ over a 2 s window, auto-recalculated |
| Rate of rise | ×2 within 3 s |
| Session accumulated dose | 10 µSv |
| Detector battery | 20% / 10% |
| Phone battery | 20% / 10% |
| Detector temperature | device events |
| Device-native alarms | mirrored |

**Outputs per level:**
- earcon;
- TTS phrase;
- watch haptic pattern;
- phone vibration;
- a high-importance notification, which bridges to the watch automatically as a **redundant** path.

**Device-side backup alarm:** thresholds are also written to the RadiaCode. Device sound and vibration stay **on**, but their event masks (`SOUND_CTRL 0x0520`, `VIBRO_CTRL 0x0530`) are set to **alarm bits only, with `CLICKS` off**. The detector stays quiet during normal use but still beeps on its own if the phone link is dead.

**Acknowledgement:** acknowledging an alarm silences repeats until the level changes. Sound profiles never switch off the high alarms or link loss (only an explicit, warned "no alarm sounds" edit does); the user's own mute is the exception and silences everything, alarms included, with a persistent "Muted" card (see docs/design/SOUND_PROFILES.md).

---

## 7. Wear OS companion

**Transport (phone → watch)**
- `MessageClient` for live values: one compact `LiveFrame` (44 bytes) **at 1 Hz for the whole survey**, whether or not the watch app is visible. The watch-side guard needs the steady stream to notice a silent phone, so there is no rate switching.
- `DataClient` for state and settings: thresholds, background, connection state.
- **Alarms** go as a priority message to the `WearableListenerService`. The watch vibrates and shows a full-screen alarm.
  - The bridged phone notification is a second, independent path.

**Watch to phone:** mute, announce, mark find, acknowledge, set background, release the detector.

**Watch UI** (Wear Compose Material3, expressive)
- **Live screen:**
  - a huge cps or µSv/h number with a curved `ArcProgressIndicator` gauge colored by level;
  - ×background and σ chips;
  - a 60 s sparkline;
  - connection and battery glyphs;
  - an `EdgeButton` for "Announce".
- The rotating crown or bezel switches between the cps, dose rate and dose pages.
- **Alarm screen:** full-color background with an acknowledge button.
- **Tile** (ProtoLayout Material3): current value, level color and sparkline, with mute and mark-find buttons.
- **Complications:**
  - SHORT_TEXT, for example "142 cps";
  - RANGED_VALUE, a dose-rate gauge.
- **Ongoing indicator:** Live Update on Wear OS 7, Ongoing Activity on older versions.

**Haptic language**

| Event | Pattern |
|---|---|
| L1 | 2 short buzzes |
| L2 | 3 long buzzes |
| L3 | Continuous strong pulse |
| Hotspot | Rising triple |
| Connection lost | Long-short-long, repeated |

Optional **haptic Geiger**: pulse rate tracks σ above background. Watch-battery cost is covered in Q23.

**Watch speaker** (optional; set on the watch's ACTIONS page or in the phone's Sound settings, newer change wins)

| Mode | Plays on the watch |
|---|---|
| Off | nothing (default) |
| Alarms | alarm earcons (`USAGE_ALARM`) plus a short spoken phrase; also the watch's own "no data from phone" alarm, which the phone can't voice |
| Alarms + speech | the above plus periodic readings (the phone's interval, threshold, items and unit) |
| Everything | the above plus Geiger ticks synthesised on the watch from the 1 Hz frames (Poisson, divider ceiling 20 tick/s) |

- **No double audio.** Every live frame says whether the phone plays in earbuds. While it does, the watch stays at alarms only. Otherwise the watch reports in `WatchStatus` what it plays, and a phone on its own speaker leaves ticks and readings to the watch. Alarms always sound on both.
- **Watch settings are respected.** Theater mode silences everything. Do Not Disturb or the vibrate/mute sound mode leaves alarms only. Phone mute also mutes the watch (speaker, haptic Geiger and alarm buzz; the screen still shows alarms).
- **Battery.** The tick stream exists only in Everything, during a live survey. Earcons use short-lived tracks.
- **Voice.** The watch uses its system TTS (Wear OS 4+). Czech and Slovak are not among the preloaded voices, so phrases fall back to English. With no engine, the watch plays tones only.
- **Earbuds paired to the watch** get the same audio, because Android routes it.

**Standalone mode** (later phase, optional): the watch runs the same `:core:protocol` over its own BLE. Only one of phone or watch can be connected at a time, so there is an explicit "hand over to watch" button.

---

## 8. UI / UX: Material 3 Expressive

**Theme**
- `MaterialExpressiveTheme` with `MotionScheme.expressive()` (spring physics).
- Dynamic color for chrome, while **radiation-level colors stay fixed and semantic**: calm → elevated → warning → danger, colorblind-safe, and always paired with shape and icon, never color alone.

**Signature element:** the hero reading sits in a **shape-morphing container** (`MaterialShapes`).
- At background it is a soft round "cookie".
- As the level rises it morphs toward a spiky "burst" and its color shifts.
- It breathes gently with each data update.

**Expressive typography:** an emphasized display style for the number, with tabular figures so digits don't jitter.

**Components**
- `ButtonGroup` for time-range selection (1 m / 5 m / 30 m / session).
- `FloatingToolbar` for field actions: mute, announce, find, background.
- `SplitButton` for "Record ▾ (session / sample)".
- `FloatingActionButtonMenu` for quick add.
- `LoadingIndicator` while scanning, a wavy progress indicator while reconnecting.

**Screens**
1. **Live (home)**
   - Hero value.
   - Secondary row: dose rate, dose, ×background, σ.
   - Strip chart with ±1σ band and threshold bands, linear or log.
   - Connection pill.
   - Floating toolbar.
2. **Map**
   - Track and heat grid.
   - Finds.
   - Current position with a live value bubble.
   - Offline region manager.
3. **Spectrum**
   - Live or accumulated, log and linear.
   - Isotope markers, ROI ratios, snapshot and compare, background subtraction.
4. **Sessions**
   - List and detail with charts, stats, map, finds and export.
5. **Device**
   - Battery, temperature, firmware and serial.
   - Device settings, locator beep, release button, diagnostics.
6. **Settings**
   - Audio modes, TTS, alarms, watch, units, display (sunlight, glove), data.

**Navigation**
- Navigation 3.
- Adaptive layout: navigation bar on phones, rail on tablets and foldables.
- Landscape: the live screen splits into hero and chart.

**Accessibility:** large touch targets (56 dp and up in glove mode), TalkBack labels, and haptic feedback on key actions.

---

## 9. Architecture

Kotlin 2.5, Jetpack Compose, coroutines and Flow, Room, DataStore and kotlinx.serialization. The app uses a vendor-neutral driver layer; RadiaCode-specific protocol code is an implementation detail of its driver, not a requirement for other detectors.

```
:app / :wear             phone and watch UI, navigation, DI, foreground service
app/.../ble, usb, lan    Android BLE, Classic SPP, USB serial/bulk and LAN transports
app/.../session          DeviceSession: connection lifecycle, reconnects and watchdogs
:core:detector           DetectorDriver, DetectorTransport, LinkProfile and capabilities
:core:detector-testkit   Shared conformance suite and loopback transports
:core:detector-<vendor>  Registered RadiaCode, Raysid, Atom, KC761, bGeigie, MultiGeiger,
                         Rad Pro, GQ, text-line, LAN, Open Gamma, shproto and ScintiCore drivers
:core:protocol           RadiaCode-only framing, DATA_BUF/spectrum decoding and simulator
:core:audiopulse         Audio-input DSP
:core:audiopulse-android Android capture and audio-input driver
:feature:audiopulse      Audio-input setup UI
:core:signal             Background estimation, σ, smoothing, trend and isotope ROI math
:core:alarms             Rule engine (pure Kotlin, testable)
:core:audio, :core:audiologic  Audio output, speech and shared watch audio logic
:core:data               Room sessions/finds/spectra, DataStore settings, backup and restore
:core:export             CSV, GPX, KML, GeoJSON, N42, RadiaCode track and spectrum XML
:core:integration-schema  Versioned integration payloads and local broadcasts
:core:integration-mqtt    MQTT and Home Assistant integration
:core:location           GNSS and track recorder
:core:wearbridge         Shared Data Layer contract
:core:designsystem       Expressive theme, level colors/shapes, shared composables
:feature/*               Live, map, sessions, spectrum, settings, detector info and integrations
```

**Data flow:** `DetectorDriver → DetectorTransport → DetectorConnection → DeviceSession / SurveyEngine →` {UI, AudioEngine, AlarmEngine, Recorder, WearBridge, LiveUpdateNotifier}. Features are gated by driver **capabilities**, not by detector brand.

**Storage**
- Accepted samples are stored at the active driver's nominal rate; push, polling and audio drivers can use different intervals.
- Row count depends on that rate and the session duration; the database and backup format are shared across drivers.
- Spectra are stored as compressed blobs per snapshot.

**Build targets**
- Phone: compileSdk **37.2**, targetSdk **37**, minSdk **31 (Android 12)**; the BLE permissions and companion presence API are available at that minimum.
- Wear: compileSdk **37.2**, targetSdk **36**, minSdk **30**.

---

## 10. Testing strategy

**Protocol**
- Golden byte fixtures for framing, DATA_BUF records and both spectrum formats, captured from a real device in Phase 0.
- Property tests for v1 delta/RLE decoding.

**Signal and alarms:** simulated streams with known hotspots, asserting:
- detection latency;
- the false-alarm rate at background;
- hysteresis.

**BLE:**
- Fault injection on the fake transport: drops, partial notifications, sequence mismatch, timeouts.
- Real-device soak test: 8 h with the phone in a pocket and the screen off, logging reconnects.

**Audio:** tick-rate statistical check, and a check that Bluetooth latency doesn't clip ticks.

**Watch:** Data Layer contract tests, plus alarm delivery with the watch app killed.

**Field checklist:**
- walk out of range and back;
- airplane-mode toggle;
- music playing;
- phone call;
- low battery;
- gloves;
- direct sunlight.

---

## 11. Phases and exit criteria

| Phase | Scope | Exit criteria |
|---|---|---|
| **0. Spike** | Project skeleton, `:core:protocol`, raw BLE connect, handshake, DATA_BUF poll, debug screen, simulator | Live cps/µSv/h on screen from your device; fixtures captured; **µSv/h conversion matches the device display**; record types and rates (gid 1/2/8, eid 1) logged |
| **1. Reliable live MVP** | FGS + CDM, reconnect + watchdog, live screen (expressive), ongoing notification, settings basics | 2 h pocket test with 0 silent drops; reconnect < 10 s after out-of-range |
| **2. Ears** | Tick / vario / anomaly modes, TTS, earbud-tap announce, alarm engine v1, connection-lost alarm | Usable field walk without ever looking at phone |
| **3. Wrist** | Wear app: live screen, haptic alarms, tile, complication, ongoing indicator, watch actions | Alarm reaches watch < 2 s; haptics distinguishable blind |
| **4. Record & map** | Sessions, GPS track, heat grid, finds with photo, offline maps, exports | Full session export opens in Google Earth / QGIS |
| **5. Spectrum** | Spectrum view, isotope markers, sample-measurement mode, K/U/Th hint, N42 export | Known sample (e.g. K-salt, thoriated item, uranium glass) identified plausibly |
| **6. Polish** | Live Update chip, QS tile, widget, sunlight/glove modes, device settings UI, diagnostics, optional standalone watch | You stop wanting the official app in the field |

---

## 12. Risks and open technical questions

| Risk | Mitigation |
|---|---|
| Single BLE connection | The phone is the sole client and relays; a release button frees the detector; watch standalone mode is an explicit handover. |
| RealTimeData rate and the purpose of `eid 1` sample blocks are undocumented | Measure in Phase 0. If they turn out to be fine-grained counts, ticks could become closer to real. |
| OEM background killing (Samsung, Xiaomi) | CDM association, FGS, a battery-exemption flow and an OEM guide. |
| Bluetooth audio latency and earbud power-saving | A continuous silent stream; a sweep-speed hint; LE Audio where available. |
| Earbud media button conflicts with music apps | Optional feature. When music is playing, fall back to watch or phone actions. |
| Firmware changes or RC-110 differences | Version-gated decoders, plus fixtures per model if you have access. |
| Reference Android and Wear apps are unlicensed | Clean-room: implement from the MIT Python, Arduino and JS libraries only. |
| Spectrum-based identification over-trusted | Clearly labelled "indicative"; show uncertainty and counting time. |

---

## 13. Safety note (in-app, one-time)

- This is not certified dosimetry.
- Thresholds are user-set.
- An audio or watch alarm can fail, for example from flat batteries or Bluetooth problems, so it must not replace judgment.
- Uranium and thorium minerals bring a dust and radon hazard: PPE, sealed sample bags, storage away from living spaces.

---

## 14. Questions for you

Each question has my proposed **default** in brackets. Reply like "defaults except 3, 9, 18" with your answers.

### A. Hardware
1. Which RadiaCode model, and which firmware version (Settings → About)? [RC-103, fw ≥ 4.8]
2. Phone model and Android version? Is it Samsung, Xiaomi, Pixel or another make? [Pixel-class, Android 15+, minSdk 31]
3. Watch model and Wear OS version? It must be Wear OS. Garmin, Huawei GT and Apple Watch are not supported. [Pixel Watch / Galaxy Watch, Wear OS 5+]
4. Which earbuds (AirPods, Pixel Buds, Galaxy Buds, other)? What does a tap or squeeze do on them with Android? [Single-tap = play/pause]
5. Do you own more than one RadiaCode, or might you? [One remembered device]

### B. How you prospect
6. Typical session length? Do you have mobile signal out there? [Up to 8 h, often offline]
7. Do you listen to music or podcasts while prospecting? [Sometimes: ticks mix in, speech ducks music]
8. Do you still want the official RadiaCode app for some things (cloud, firmware updates, its tracks)? [Yes, occasionally → "Release detector" button]
9. What do you mostly look for: uranium minerals, thorium (monazite and similar), K-rich rocks, old mine dumps, fallout Cs-137? [U + Th minerals, mine dumps]
10. Which country or region? This decides the offline map region and anything locale-specific. [Ask, no assumption]
11. How do you use the stick: height above ground, sweep speed, stop and measure? [5–10 cm, slow sweep, stop on anomaly]
12. Where is the phone during a walk: pocket or backpack with the screen off, or a chest or arm mount? [Pocket, screen off]
13. Do you put found rocks directly on the detector to measure them, or keep a distance? [Contact measurement → sample mode]

### C. Audio and speech
14. Which default sound mode: Geiger ticks, variometer pitch, anomaly-only, or mixed? [Mixed: soft ticks + pitch accent on anomaly]
15. Which languages for speech and for the app UI? [English; tell me if you want another]
16. Is it OK if an earbud tap is "taken over" to announce the reading, even when music is playing? [Yes, toggleable]
17. What should be spoken periodically, and how often? Options: cps, µSv/h, ×background, trend, accumulated dose. [Every 60 s, only if changed > 20%: "µSv/h + ×background + trend"]
18. Should alarms also sound through the phone speaker in case the earbuds are out or flat? [Yes for L2+ and connection lost]

### D. Alarms
19. What are your preferred thresholds? [Relative ×3 / ×10 background; absolute 1 / 10 / 100 µSv/h; hotspot 4σ]
20. Do you want a session accumulated-dose alarm? [10 µSv]
21. Should the app also write thresholds to the RadiaCode itself as a backup alarm? [Yes: device clicks off, device alarm beep and vibration on, so it alarms by itself if the phone link dies]
22. How long without data before the connection-lost alarm fires? [Warn 5 s, alarm 15 s]

### E. Watch
23. Do you want a "haptic Geiger" (continuous pulses scaled to intensity) on the watch, despite the battery cost? [Off by default, toggle]
24. Do you need standalone watch mode, where the watch connects directly with the phone left behind? [Later phase, optional]
25. Which watch surfaces do you care about: app, tile, complication, ongoing indicator? [All]
26. Which watch actions matter most? Options: announce, mute, mark find, acknowledge, set background. [All five; announce is the main button]

### F. Data, maps and export
27. Do you want GPS tracking and maps? Which map style: topo, satellite, plain? [Yes, OSM topo, offline]
28. Should finds include photos? [Yes]
29. Which export formats? Options: CSV, GPX, KML, GeoJSON, N42 spectra, RadiaCode-app-compatible files. [CSV + GPX + KML + N42]
30. Do you want cloud backup or sync (for example Google Drive), or local storage plus manual export? [Local + manual export]
31. Do you want public sharing (Safecast and similar) or a private-only app? [Private]

### G. Design
32. App name? Any icon or brand-color ideas? [Placeholder "FieldTick", amber or green accent]
33. Should the big hero number be cps or µSv/h? [cps, with µSv/h secondary]
34. Which units: µSv/h, µR/h, nSv/h, cps, cpm? [µSv/h + cps]
35. Dynamic wallpaper color, or a fixed brand palette? Should dark theme be the default? [Dynamic chrome, fixed level colors, follow system, plus sunlight mode]
36. Do you want a landscape or mounted-phone layout? [Yes, later]

### H. Project and process
37. Distribution: personal sideload, Play Store, or F-Droid? Open source, and under which license? [Sideload first; open-source Apache-2.0 / MIT]
38. BLE layer: thin own wrapper (full control) or Nordic `ble-ktx` (proven)? [Thin own wrapper over a strict queue]
39. Your Android background: will you read and modify the code, or just use the app? [Read occasionally]
40. Is Android Studio installed, and can you connect the phone and watch over ADB for testing? I can't touch your hardware, so you'll run the field tests. [Yes]
41. What must the **first build you take to the field** contain? [Phase 0–2: live screen, reconnect, ticks / vario, TTS, alarms]
42. Is there anything about the official RadiaCode app you specifically dislike or love? That steers the UX.
43. Should I start Phase 0 right away and scaffold the Gradle project in this folder (and `git init`)? [Yes, after your answers]


---

## 15. Decisions and research updates (2026-12-23)

### 15.1 Your answers

| # | Decision |
|---|---|
| 1–5 | **Hardware:** RC-110 on the newest firmware; an RC-103 can be borrowed. An Android phone (Android 17). A Wear OS 6 watch (API 36; no Wear OS 7 yet, so use an **Ongoing Activity**, not a Live Update). Bluetooth earbuds (tap = play/pause). Group prospecting with friends. |
| 6–13 | **Field use:** sessions ≤ 4 h, usually with mobile signal. Music optional. Official app still used sometimes (keep **Release detector**). Targets: U/Th minerals and mine dumps in CZ/SK. Sweep speed slow to fast, stopping on anomalies. **Phone in pocket, screen off; the watch is the main display.** A proper **rock measurement mode** that ranks the most active finds, compares them with friends and shares a photo card. |
| 14–18 | **Audio:** mixed ticks plus a pitch accent on anomalies. TTS uses whatever engine the phone has. Earbud tap announces the reading. Periodic speech every 60 s, only on >20 % change. **Phone-speaker alarms: toggle, default OFF.** |
| 19–22 | **Alarms:** defaults ×3/×10 background, 1/10/100 µSv/h, 4σ, **all user-settable**. Session dose alarm at 10 µSv. Device alarms: clicks off, alarm beep and vibration on. Data watchdog: warn at 5 s, alarm at 15 s. |
| 23–26 | **Watch: app only, with no tile and no complication.** Haptic Geiger off by default. Standalone mode later. All watch actions. |
| 27–31 | **Data:** offline OSM topo maps. Photos on finds. Exports: CSV, GPX, KML, N42 **plus native RadiaCode `.rctrk` and spectrum XML**. **Cloud backup to Google Drive.** Occasional sharing to **Žhavá místa**. |
| 32–43 | **Product:** name FieldTick (placeholder). **Hero value is µSv/h**, switchable to cps. Units µSv/h + cps. Dynamic colour for chrome, fixed level colours. Sideload first, open source. Thin own BLE wrapper. You read the code occasionally. ADB access granted. First field build = Phases 0–2. **Dislikes about the official app: no watch support, messy and noisy, old-looking, unreliable connection.** |

### 15.2 What the research changed

**Protocol**
- **Record layouts are declaration-driven.** Firmware 4.15 changed DATA_BUF layouts: 16-bit real-time flags, gid 4 is now DoseCounter, gid 5 is MeasData, and alarm Events carry a payload. A fixed-struct decoder (as in cdump) silently drops the rest of the buffer **exactly when an alarm fires**. The decoder therefore reads the device's `[DataStructure]` declarations, with bundled 4.14/4.15 fallbacks. Derived from ha-radiacode (MIT).
- **Units are confirmed.** Dose rate on the wire is R/h or rem/h; µSv/h = raw × 10 000, and the same factor gives µSv for dose. `.rctrk` stores µR/h = raw × 10⁶. Check against the device screen on hardware.
- **Readings use phone receive time.** The device's DATA_BUF timestamps are anchored about 128 s in the future and drift.
- **The backlog is discarded.** The DATA_BUF backlog is drained after every (re)connect so stale alarms aren't replayed.

**RC-110 specifics**
- 14³ mm CsI(Tl) crystal, about **77 cps per µSv/h**; indoor background is about 13–30 cps.
- That is about 2.5× the cps of an RC-103, so **"× background" must be captured per device**. This matters when comparing finds with friends: compare in µSv/h or ×background, never raw cps.

**GrapheneOS**
- **TTS:** the default engine (GrapheneOS Speech Services) is **US English only**. For Czech or Slovak speech, install **RHVoice** (F-Droid). The app checks `isLanguageAvailable` and falls back to English phrasing.
- **Location:** use the platform `LocationManager` (GPS), not Fused.
- **CompanionDeviceManager** is present, but its presence behaviour still needs on-device verification.

**Watch link on GrapheneOS: risky**
- An open forum thread (2026-12-14) reports a Wear OS watch that won't connect to a phone on a de-Googled Android build.
- Your watch is paired, so **verify the Data Layer first** (Phase 0 includes a ping/pong).
- If it fails, grant *Nearby devices* to sandboxed Play services **and** Galaxy Wearable, both in the Owner profile.
- Fallbacks:
  - bridged phone notifications (these depend on Galaxy Wearable's notification access);
  - watch-standalone BLE mode.

**Google Drive backup — decision (2026-12-26): opt-in build flag, off by default.** Users back up with the Android share sheet / *Save to…* / the automatic folder and restore from a picked file; no account or OAuth setup. The direct Drive sync below is only compiled with `-Pfieldtick.driveSync=true` (README no longer advertises it; see docs/RELEASING.md). When enabled it:
- Uses the **Drive REST API + AppAuth + WorkManager**, scope `drive.file`.
- **Your action:** create a Google Cloud OAuth client (Android type), enable custom-URI redirects and set the consent screen to *In production*. Otherwise refresh tokens expire after 7 days.
- SAF export remains as a manual fallback.

**Žhavá místa** (zhavamista.cz, Spolek Žhavá Místa z. s.)
- There is **no public API docs and no way to prefill a submission**; their own beta app has no share target.
- Sharing therefore means:
  1. export `.rctrk` (their best-supported route format) or a point (value, GPS, photo);
  2. open `mapa.zhavamista.cz/?lat=…&lng=…&zoom=…`;
  3. fill in their form.
- Per-user **API keys exist** (`X-API-Key`, used for Garmin). Ask the operators (radiation@zhavamista.cz) for docs and permission before automating anything.
- Their rules ask people **not to publish small U/Th occurrences, protected areas or open mine workings**. So: **share privately by default, with an optional coordinate blur.**
- Their beta app already connects to RadiaCode detectors, so they may also be collaboration partners.

**File formats** (verified against real exports)
- **`.rctrk` (Android export):**
  - Tab-separated, LF line endings, no BOM.
  - Line 1: `Track: <name>\t<serial>\t <comment>\tEC`.
  - Header: `Timestamp Time Latitude Longitude Accuracy DoseRate CountRate Comment`.
  - Timestamp is a FILETIME; Time is UTC `yyyy-MM-dd HH:mm:ss`; DoseRate is µR/h; CountRate is cps.
  - Always use `Locale.ROOT` (a Czech locale would write decimal commas).
  - Newer app builds add Altitude/Temperature columns, so import by header name.
- **Spectrum XML:** BecqMoni `FormatVersion 120920` with UTC times without `Z`. Don't wrap `Name`/`SerialNumber` in CDATA (InterSpec then loses the model).
- **N42:** the minimal valid skeleton is recorded in the research notes.

### 15.3 Plan adjustments
- **Watch scope:** Phase 3 adds a **watch-side guard service** with an Ongoing Activity. It vibrates if the phone goes silent, even when the watch app isn't open. Arming is automated at survey start (`WearBridge.openWatchApp`):
  1. `RemoteActivityHelper` opens the watch app (`fieldtick://watch/open`), and the app starts the guard from the foreground;
  2. if the guard hasn't reported RUNNING shortly after, the phone sends `/fieldtick/open`, and the watch retries the start from its Data Layer listener;
  3. if Android refuses that background start, the watch posts an "Open FieldTick to arm the guard" notification (full-screen where allowed), and one tap arms it.
  **Still to verify on the Galaxy Watch:** which step succeeds in practice. Check the watch log for `guard start refused`.
- **Update (2026-12-23): tile and complications are back in**, at your request. Complications: "Dose rate" (µSv/h or cps, following the watch app's unit; short/long text and a log-scale gauge) and "Cumulative dose" (session dose; the long form adds the detector's own total). Tile: dose rate with a log gauge in the level colour, cps ± error, session and detector dose, Mark find, Announce and Open. The phone sends the detector total and the session-dose threshold in LiveFrame revision 4. A value older than 15 s is never shown as current: it changes to "–" plus its age.
- **Phase 4:** adds `.rctrk` and spectrum-XML export, a **rock measurement leaderboard**, a shareable **find card** (photo plus value overlay) and the Žhavá místa export flow.
- **Phase 4/6:** Drive backup moves to Phase 6, since it needs your OAuth client.

---

## 16. Historical Phase 0 progress (2026-12-23)

The following is the original RadiaCode spike status, retained for context. Current multi-detector status is in §17.

**Done, in code**
- **Gradle build:** Gradle 9.9.4, AGP 9.5.3 (built-in Kotlin 2.5.0), compileSdk 37.2. Modules: `:core:protocol` (pure JVM), `:core:wearbridge`, `:app`, `:wear`.
- **`:core:protocol`:**
  - framing and reassembly with echo-header resync;
  - dirty-link quiescing after a failed command, plus a fast abort when GATT drops;
  - schema-driven DATA_BUF decoder;
  - spectrum v0/v1 decoder with format detection;
  - handshake with backlog drain;
  - VSFR read/write, locator beep, spectrum reset;
  - a **byte-level RC-110 simulator** with fault injection.
  - **37 tests**, including tests on captured device bytes.
- **Phone app:**
  - GATT transport (serialised ops, typed callbacks);
  - scanner;
  - session with reconnect/backoff, 2 Hz polling, data watchdog and alarm hysteresis;
  - foreground service with a wake lock;
  - ongoing notification with an Android 16+ Live Update chip;
  - alarm notifications;
  - Data Layer relay and ping;
  - an expressive live screen (shape-morphing hero, error-band chart, diagnostics);
  - raw DATA_BUF capture to `Android/data/app.fieldtick/files/captures/`.
- **Watch app:** live screen, alarm haptics (alarm usage, so they work in the background), the guard service with an Ongoing Activity, and an "Announce" action back to the phone.
- **Not yet in this build:** ticks/TTS, background-relative and σ alarms (Phase 0 alarms are absolute only: 1/10/100 µSv/h), and device-settings writes. Read and log SOUND_CTRL/VIBRO_CTRL before ever writing them, since the register read format is unverified.
- **Review:** two independent review passes (protocol, Android) ran, and their critical and high findings are fixed.

**Still to do in Phase 0**
- Install on the phone and watch.
- Connect to the RC-110 and confirm that µSv/h matches its screen.
- Collect DATA_BUF captures as fixtures.
- Measure the record mix and rates.
- Run the watch ping/pong.
- Run a 30-minute screen-off soak.

---

## 17. Implementation status (2026-12-24)

The app is multi-detector and multi-transport. The table summarizes the current layout; a full app build is separate from the focused documentation and driver checks used during this documentation update.

| Module | What it does |
|---|---|
| `:core:detector` | Vendor-neutral driver API: `DetectorDriver`/`DriverRegistry`, `GattProfile`, `DetectorConnection` (events + typed commands), `Capabilities`, diagnostics, firmware types, settings snapshot/restore |
| `:core:detector-radiacode` | RadiaCode BLE/USB driver and the RadiaCode simulator driver (on top of `:core:protocol`) |
| `:core:detector-raysid`, `:core:detector-atom`, `:core:detector-kc761`, `:core:detector-bgeigie`, `:core:detector-multigeiger` | Registered BLE drivers; see their driver-specific documents and the generated README list |
| `:core:detector-radpro`, `:core:detector-gqgmc`, `:core:detector-linegeiger`, `:core:detector-opengamma`, `:core:detector-shproto` | Registered USB serial/bulk drivers, including configurable text-line and spectrum protocols |
| `:core:detector-lan` | TCP/HTTP transports, generic JSON HTTP and uRADMonitor drivers |
| `:core:audiopulse`, `:core:audiopulse-android`, `:feature:audiopulse` | Audio-input DSP, Android capture, audio driver and setup UI |
| `:core:detector-scinticore` | ScintiCore WIM BLE + DPU UART drivers from the upstream spec/firmware, plus a WIM simulator (`experimental`, offered only in developer mode). ScintiCore itself is a supported driver |
| `:core:detector-testkit` | Conformance suite every driver passes |
| `:core:protocol` | Framing, schema-driven DATA_BUF decoder, spectrum decoder, VSFR access and a byte-level RC-110 simulator (implementation detail of the RadiaCode driver) |
| `:core:signal` | Background (automatic and captured), σ/hotspot, rock measurement and score, isotope hints |
| `:core:alarms` | Alarm ladder with hysteresis, re-alerts and acknowledgement; mirroring of the detector's own alarms |
| `:core:audio` | Android audio output: tick stream, TTS, earbud buttons, routing |
| `:core:audiologic` | Pure JVM, shared with the watch: synth (ticks, pitch accent, earcons), phrases (en/cs/sk), announcement scheduling |
| `:core:data` | Room <!-- BEGIN GENERATED: room-version -->v21<!-- END GENERATED: room-version --> (v3 rock protocol; v4 `deviceDriver`/`deviceKey` on sessions, rocks, spectra and `sessions.firmwareBuild`; v5 custom GPX map layers; v6 moves their payload out of the database into `filesDir/map-layers/`), DataStore settings (backgrounds keyed by storage key, `device.lastDriverId`), backup and restore (incl. `device-snapshots/` and `map-layers/`) |
| `:core:export` | CSV, GPX, KML, GeoJSON, N42, `.rctrk` and spectrum XML |
| `:core:drive`, `:core:drive-api` | Optional direct Google Drive sync (AppAuth, `drive.file`): `:core:drive` is on the classpath only with `-Pfieldtick.driveSync=true` and shows its UI only with an OAuth client ID; `:core:drive-api` is the dependency-free `DriveBackup` contract |
| `:core:integration-schema`, `:core:integration-mqtt` | Versioned integration payloads, local broadcasts, MQTT and Home Assistant discovery |
| `:core:location`, `:core:designsystem`, `:core:model`, `:core:wearbridge` | GNSS, the shared theme (including sunlight mode), models, and the pinned phone↔watch wire contract |
| `:feature:community` | Community-data abstraction: `CommunitySource` (+ `SourceInfo`: id, name, badge, attribution, licence, capabilities, coverage Bulk/Viewport, marker shape, politeness `GateConfig`, texts), normalised records (`CommunityPoint/Route/Station`, `Reading` with µSv/h only when convertible + documented `conversion`), shared plumbing (`PoliteHttpClient` with per-server `RequestGate`, coalescing, conditional GET; `ResponseCache`; `CachedLoader` TTL/revalidate/stale-fallback; `AreaGrid` quantised boxes), shared filter model, one `CommunityViewModel` for all sources (one selection, merged near me, search, per-source filters), shared UI (layer rows, status chips with source badges, detail sheet, legend, `CommunityMapPlugin` per source) |
| `:feature:community-testkit` | `CommunitySourceContract`: the tests every source passes (MockWebServer, hand-made fixtures) |
| `:feature:zhava` | Žhavá místa source (bulk list + routes in view + details + search; hexagons, so they never look like an own find's diamond) |
| `:feature:safecast` | Safecast source (viewport-driven `/measurements.json` circle per quantised box, ≥ zoom 11, ≤ 1000, captured ≥ 10 years; bGeigie drives on tap; import search; hexagons) |
| `:feature:*` | live, map, sessions (rock ranking), spectrum (live and snapshot modes), settings, detectorinfo (Detector details, firmware card, hand-off review) |
| `:app` | Engine (`SurveyEngine`), foreground service, BLE/SPP/USB/LAN/audio transports, CompanionDeviceManager presence, discovery and routes. User-visible engine texts follow the app locale (`ResourceEngineTexts`). |
| `:wear` | Live screen, alarm haptics and screen, guard service with an Ongoing Activity, watch actions, test alarm |

**Behaviour settled in code**
- **Driver layer (Phase 2, docs/drivers/PHASE2_WIRING_PLAN.md):** the app talks to every detector through `DriverRegistry` (`AppGraph.DRIVERS`). Scanning attributes results to drivers; `DeviceSession` collects the driver's events and runs typed commands; every control, the spectrum screen, rock-wizard spectrum steps, device-alarm read/write and the live "≈" estimated-dose marker are gated on `Capabilities`, never on the brand. A detector without `DOSE_RATE` gets µSv/h = cps / Cs-137 sensitivity, flagged as derived; without `DEVICE_UNCERTAINTY`, Poisson errors. RadiaCode and the simulator keep bare-serial storage keys (no data migration); other drivers use `driver:serial`.
- **Firmware hand-off:** for drivers that declare a vendor-app update path (currently RadiaCode), Detector details › Firmware saves a settings snapshot (`files/device-snapshots/`), releases the detector with auto-reconnect off and opens the vendor app; on return FieldTick reconnects, compares firmware and settings and offers a one-tap restore (calibration only after a second confirmation, written with cdump's `ENERGY_CALIB` and read back).
- Detector dose-rate alarms (DR_LEV1/2) are mirrored only while the app's own data is stale (no samples for `noDataWarnMs`, or the link is degraded). They are mirrored at the level the register values map to, which avoids double alarms on a healthy link.
- The registers are read on connect even when backup-alarm writing is off.
- Background-spectrum edits made anywhere apply to isotope hints at once.
- Settings › Alarms › Test also vibrates the watch, over `/fieldtick/alarm_test`, without touching its alarm state.
- The Live screen warns, with a deep link to fix it, when alarm notifications are blocked.
- **Experimental detectors** have their own switch (Settings › Diagnostics › Detectors › *Experimental detectors*, `UiPrefs.experimentalDetectors`, on by default). It shows drivers flagged `experimental` (labelled "Experimental" in every picker) and opens their experimental capabilities. Developer mode is separate and only gates simulators and debug tools (`DriverRegistry.visibleTo`). Maturity criteria: [docs/drivers/ADDING_A_DETECTOR.md](docs/drivers/ADDING_A_DETECTOR.md#maturity-and-promotion-criteria).
- **Watch app from the phone** (sideload builds): Data Layer APK transfer plus `PackageInstaller` on the watch when FieldTick is already there, ADB over Wi-Fi with a pairing code when it is not; the APK's package and signing key are checked first. `-Pfieldtick.playBuild=true` compiles all of it out for Google Play ([docs/RELEASING.md](docs/RELEASING.md)).
- **Backup needs no account.** Settings › Backup builds one ZIP (`FieldTick-backup-<local date_time>-v<version>.zip`) and offers:
  - the share sheet (Drive, Nextcloud, e-mail …);
  - *Save to…* (`ACTION_CREATE_DOCUMENT`, with progress and cancel; a half-written document is deleted);
  - an automatic folder backup (`ACTION_OPEN_DOCUMENT_TREE` plus WorkManager: daily and/or after a session, keeps the newest N, never touches other files). A picked folder is probed first (create, list, delete); a provider that refuses is explained in the UI.
  - Restore copies the picked file to the cache, then stages it.
  - Backup bookkeeping (last backup, folder, reminder) lives in its own DataStore, not in `AppSettings`, so a restore can't bring back stale values. A reminder shows on the Backup screen and the Settings root when the last backup is older than N days (default 7), and only once there are sessions or finds.
- **A failure never looks like "all clear"** (safety review, 2026-12-23):
  - only accepted samples (finite count rate) count as fresh data, in the engine and in `DeviceSession`;
  - an unknown dose rate is carried as unknown ("–"), never 0, and freezes the dose-rate rules;
  - a reading older than the no-data warning is not shown as live (notification, watch frame link → NO_DATA; the
    watch also ages the reading by when `timestampMs` last changed);
  - bulk commands hold off the watchdogs for at most 10 s;
  - audio blocked/dead or TTS failed for 8 s → one "Audio off – open FieldTick" NOTICE on the watch per episode;
    an expected watch that stops receiving (30 s) or whose guard didn't arm is announced in the earbuds; both are
    listed in the ongoing notification;
  - the watch's "phone silent" alarm snoozes for 2 min when acknowledged; the guard auto-stops only after 2 h of
    silence, with a distinct final buzz and a notification;
  - the audio render loop restarts after a crash (bounded); the session wake lock is renewed hourly.

**Community layers (Žhavá místa + Safecast)**
- Adding a source = one module implementing `CommunitySource` + one line in `app/ui/map/CommunitySources.kt` (order = draw order; the last draws on top and gets taps first; `SurveyMap` now dispatches plugin taps topmost-first).
- Safecast API facts (github.com/Safecast/safecastapi, api.safecast.org/en-US/home): no bbox query, only `latitude/longitude/distance` (metres); `per_page` ≤ 1000; reads need no key; no published rate limit ("finite capacity… be courteous", Tilemap README). Data CC0 (safecast.org/data). Tile layers (`s3.amazonaws.com/te512.safecast.org/{z}/{x}/{y}.png`) have no stated third-party policy → **not used**.
- Conversion: 334 CPM/µSv/h for `cpm` with no device (bGeigie, LND 7317), per-device 350/100/132 from Safecast's export SQL; everything else raw. bGeigie readings are drives ~1 m above the road; the intro says so.
- Žhavá regression check: 21 of 24 `MapZhavaScreenshotTest` images are pixel-identical before and after the refactor; the layers sheet (shape glyph, licence link) and legend (per-source rows, fixed "100" tick) changed on purpose. Community photos were never loaded on device before (no `LocalZhavaImageLoader` was provided); the Map tab now provides the loader.

**Needs on-device verification** (representative phone, detectors and watch; the multi-driver hardware matrix remains open)

Simulators and protocol fixtures do not establish physical validation for any driver. Device-specific checklists are in `docs/drivers`, including [RADIACODE.md](docs/drivers/RADIACODE.md).

- **Community layers:** Safecast hexagon SDF and Žhavá diamonds side by side in MapLibre (Robolectric screenshots use the schematic stand-in on a grid, not the real base map); taps on overlapping markers go to Žhavá (top); Safecast loads after zooming ≥ 11 and pans within a box don't re-request (`adb logcat` OkHttp / count requests); a drive opens and fits; Safecast `captured_at` format in real answers (parser accepts ISO and `yyyy/MM/dd HH:mm:ss Z`); Žhavá photos now load.
- **Protocol and units:** µSv/h matches the detector screen. Measure the DATA_BUF record mix and rate, and collect captures as fixtures.
- **Register writes** (SOUND_CTRL, VIBRO_CTRL, DR_LEV, display, dose reset, locator beep) were made from cdump semantics; the register read format is unverified. Check the logged read-back before and after a write.
- **Device alarm events:** check the event payload units, and that DOSE_RATE_ALARM1/2 arrive when the DR_LEV thresholds are crossed.
- **Isotope classifier:** check its thresholds against real RC-110 spectra (log `reducedChiSquare`).
- **CompanionDeviceManager** presence wake-ups on GrapheneOS.
- **Background audio start rules on Android 17:** a background start must wait for "Enable audio".
- **Earbud gestures** on Bluetooth earbuds (single, double and triple tap).
- **Speech under Android 17 background-audio hardening.** TTS audio is played by the engine's process, not by FieldTick. Check with the screen off: `adb shell cmd audio set-enable-hardening enable`, then look for the engine package in `adb shell dumpsys audio | grep AudioHardening`. If it is silenced, fall back to `synthesizeToFile` played through FieldTick's own track.
- **Watch speaker** on a Wear OS watch:
  - which TTS engine and voices exist (`FieldTickAudio` log line "watch TTS ready");
  - loudness of the earcons and ticks;
  - battery use per hour in Everything mode;
  - earbuds paired to the watch.
- **Data Layer** on a de-Googled Android build with a Wear OS watch:
  - ping/pong;
  - the guard-arming chain above;
  - alarm haptics with the screen off;
  - the bridged-notification fallback.
- **Backup without an account** (share sheet, Save to…, automatic folder backup):
  - that the Google Drive app appears as a share target and in the `ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT` pickers on GrapheneOS with sandboxed Play;
  - whether Drive's folders can be picked for automatic backup (`ACTION_OPEN_DOCUMENT_TREE`); expected: no. FieldTick then explains this and falls back to reminders;
  - that the chooser reports the picked app, so "Last backup … shared to Drive" is recorded;
  - restore of a ZIP opened straight from Drive.
- **Direct Drive sync** (opt-in build flag `-Pfieldtick.driveSync=true`, off by default): needs your OAuth client (see §15.2).
- **Soak:** a 30-minute screen-off run, then a 4-hour field session (battery, reconnects, recording flushes).
- **Driver layer on the RC-110:** sample rate and watchdog unchanged over 30 min; raw DATA_BUF captures still written; Connect sheet shows "RadiaCode"; hand-off round trip with the official app installed and not installed; settings restore after a firmware update (read-back in the log); calibration restore (`WR_VIRT_STRING ENERGY_CALIB`, then CHN_TO_keV_A0..A2 read back) only on a unit whose calibration you have noted down.
