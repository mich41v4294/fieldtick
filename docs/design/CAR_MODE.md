# Car survey mode (phone driving UI and the shared car-session core)

Roadside prospecting and driving surveys (like bGeigie drives): record a drive with GPS and dose, find hotspots along the road, drop "to revisit" pins with one big button or a voice command, export the drive. Two front-ends use ONE core: the phone's car screen (`app`, `ui/car`) and the Android Auto app (module owned by the `android-auto` agent). The front-ends contain no survey logic.

Not a certified dosimeter, not a navigation or driving aid. Wording stays factual ("0.31 µSv/h", "Hotspot"), never a health claim.

## Where the code lives

| What | Where |
|---|---|
| Pure core: tracker, segmentation, hotspots, alert policy, safety lock, state machine, summary, exports, event payloads | new JVM module **`:core:car`**, package `app.fieldtick.car` (depends on `:core:model`, `:core:audiologic` for `SpeechLanguage`, `:core:export`, `kotlinx-coroutines-core`); contract in `CarContract.kt` |
| The engine adapter (`AppCarEnginePort` over `SurveyEngine`/`SurveyState`/the database), settings mapping, drive export, suggestion monitor | `app`, package `app.fieldtick.car` |
| Phone car screen (`CarModeActivity`, `CarScreen`, `CarViewModel`), Live entry and suggestion banner | `app`, `ui/car/` |
| Android Auto screens | `app`, package `app.fieldtick.carapp`, source set `app/src/auto` (compiled only with `-Pfieldtick.androidAuto`, default on for sideload and off for Play, see `docs/ANDROID_AUTO.md`); reads the hub only |

Front-ends get the single live instance through the **`CarSessionHub`** interface that `:core:car` declares and `AppGraph` provides as **`AppGraph.carSession`** (a `CarSurveyController` over `AppCarEnginePort`). The Auto service runs in the same process as the phone app (a Car App Library `CarAppService` is a normal service of the app's process), so it reads `FieldTickApp.graph.carSession`. `carSession` is created lazily on first use; the controller starts in `IDLE` with `startBlock = NO_DETECTOR` and never starts anything on its own.

## State model

```
CarPhase:  IDLE ──start()──► DRIVING ──stop()──► SUMMARY ──dismissSummary()/start()──► IDLE
```

- `IDLE`: no drive. `CarSurveyState.startBlock` says why `start()` would be refused right now (null = can start).
- `DRIVING`: a drive session is recording. Link loss and GPS loss do **not** leave this phase; they are flags (`linkLost`, `gpsLost`) because a drive must survive a tunnel or a Bluetooth hiccup. Missing data is a gap: the tracker closes the open bin and starts a new track segment (no distance is invented across a gap longer than 10 s).
- `SUMMARY`: the drive ended; `summary` is a `DriveSummary`. Stays until dismissed or a new drive starts. (The summary is recomputed from the stored samples, so it also works after a restart: see below.)

`CarStartBlock` (why start is refused): `NO_DETECTOR` (no connected detector / survey not running), `NO_GPS_PERMISSION`, `LOCATION_OFF`, `WALK_RECORDING_RUNNING`. `start(replaceRunningRecording = false)` returns `CarStartResult.Blocked(reason)`; for `WALK_RECORDING_RUNNING` the phone UI asks "Stop the walk recording and start a drive?" and calls `start(replaceRunningRecording = true)`. **A running recording is never silently converted or mixed** (a walk is not a drive). Auto never passes `true`; it shows "Stop the current recording on the phone first".

**Detector not connected**: the car core never connects anything. The phone's normal flow connects the detector; car mode only needs `SurveyState.isRunning` and a reading. `start()` turns the engine's recording on (`EngineCommands.startRecording()`); if the engine survey is not running it is `NO_DETECTOR`.

**Link lost mid-drive**: `linkLost = true`, the dose shows `—` (never the last value as if live; `readingStale`), one low-priority cue "Detector lost" (rate limited), recording continues (positions of the track keep being recorded by the engine). When the link returns: `linkLost = false`, cue "Detector back".

**Process restart mid-drive**: the engine resumes an interrupted recording by its own rules (`resumeWithinMs`) when the detector reconnects. The controller, on construction, asks the port for the newest drive session (`CarEnginePort.openDriveSession()`: the highest session id carrying a `drive` event). Only if the engine then records exactly that session (within 20 s) does the controller re-enter `DRIVING`, replaying the stored samples through the tracker (deterministic, see below) so hotspots and distance are not lost. Otherwise the phase stays `IDLE`; the finished drive is an ordinary session in Records and can be exported from there.

## Sampling, segments, hotspots (pure, deterministic)

Recording stays at the engine's ~1 Hz: nothing is dropped. All car logic is a *derived layer* over the samples, so it can be replayed from stored samples (`DriveAnalyzer.analyze(samples, params)` = feeding the same samples through the incremental `DriveTracker`; tests prove the two agree).

**Speed** is the displacement over a 5 s window, never between two single fixes (GNSS jitter at standstill would read as a sprint; same method as `CoverageMarker.speedWithWindow`). The fix's own Doppler speed is used only until the window has filled.

**Distance** is not the sum of fix-to-fix steps (a parked car with a wandering GNSS fix would add kilometres). It comes from the shared `DistanceAccumulator` in `:core:geo`, the same filter the walk recorder, the session statistics, the trim/share totals and the group outing archive use: a fix counts only when it is farther from the last accepted anchor than `max(8 m, 2.5 × sqrt(accAnchor² + accFix²))` and the next fix confirms it (or the Doppler speed is ≥ 1 m/s); a Doppler speed under 0.5 m/s with a modest displacement means standing. Fixes without an accuracy assume 3 m, so only the 8 m floor applies. Fixes over 50 m accuracy (30 m while driving) and impossible jumps are ignored. A gap restarts the anchor.

**Distance bins ("adaptive integration")**: a bin closes after ≥ `binDistanceM` (default 25 m; 10/25/50/100 m) of track and ≥ 1 s, or after 30 s (standing in traffic). A bin's count rate is Σcounts / Σlive time over its samples, so a slow bin integrates longer (more counts, less noise) and a fast bin is short in time but equal in space: values are not smeared along the road at speed. Samples without a usable fix (none or accuracy > 30 m) contribute nothing and are counted in `droppedNoFix`.

**Detector lag**: the dose a sample reports is an average over the last seconds; the *position* assigned to a bin is the track position `detectorLagS` (default 2 s) before the bin's midpoint (interpolated between the stored fixes, so it may lie before the bin's first sample). Hotspot and revisit-pin positions use this corrected position (at 20 m/s an uncorrected pin would sit 40+ m past the source; `SurveyEngine.markFind` takes the *current* fix, which is exactly why car mode does not use it).

**Too fast for spot finds**: a bin is `tooFast` above `tooFastKmh` (default 50 km/h, setting), with hysteresis (leaves at 90 % of the threshold) and a 3 s minimum so a short dip does not split a segment. `SpeedSegment(startMs, endMs, tooFast, distanceM)` lists the contiguous runs. A too-fast hotspot is still reported (the detector did see it) but carries `tooFast = true`: "something here, too fast to localise". Coverage (below) shrinks accordingly.

**Hotspots along the road**: the road background is the running median of the last 60 non-hotspot bins' dose rates (needs ≥ 8 bins; until then no hotspot, only a floor-based "high" check). A bin is *elevated* when its Poisson excess is ≥ `hotspotSigma` (default 5σ: (N − b·T)/√(b·T)), its dose rate is ≥ `hotspotRatio` × background (default 1.5) and its excess is ≥ `hotspotMinDeltaMicroSvH` (0.03 µSv/h; below that it is noise for a 1" detector at speed). Consecutive elevated bins form one hotspot (a hotspot ends after 2 non-elevated bins, re-arm hysteresis at ratio 1.2). `RoadHotspot(seq, startWallMs, lat, lon, speedKmh, peakDoseRate, peakCps, ratio, sigma, lengthM, tooFast)` where lat/lon is the lag-corrected position of the peak bin. Events: `HotspotStarted` (for the voice cue) and `HotspotEnded(RoadHotspot)` (final, stored).

**Revisit pins ("Mark spot")**: `markSpot()` at any speed; always allowed, also while locked, also too fast. The pin is placed at the lag-corrected position of "now" (the track position `detectorLagS` ago) with the peak dose of the last 10 s. It is a `RevisitPin` (not a `Find`): no photo, no name, no rock, never public. Persisted as a session event of kind `revisit` (flat JSON payload, `DrivePayloads`), not in `finds`: no schema change, a pin dies with its drive, and it can never reach publication paths (Žhavá místa, cards, public exports, MQTT/Safecast). Other event kinds of a drive: `drive` (written when the drive starts: marks the session as a drive, carries the parameters) and `drive_hotspot` (written when a hotspot ends). Pins are listed in the drive summary count and exported as GPX waypoints / KML placemarks. Showing pins on the map is not done yet (the map reads `finds`); `SessionDao`/`EventDao.payloadsOfKind("revisit")` returns them all. Converting a pin into a real find later is a normal "mark find there" action on the phone.

## Voice and alert policy

Car cues are **separate** from the engine's dose, level and link alarms. The engine's alarms are never rate limited, delayed or reworded by the car core; they keep their own audio/notification path (and on the phone UI the level colour). `CarAlertPolicy` only governs the car cues listed below.

| Cue | Priority | Words (en) |
|---|---|---|
| `DriveStarted`, `DriveStopped` | confirmation | "Drive started." "Drive stopped." |
| `SpotMarked`, `SpotNotMarked` (no fix) | confirmation | "Spot saved." "No position." |
| `Hotspot(dose)` | normal | "Hotspot, 0.4 microsieverts." |
| `TooFast` | low | "Too fast for spot finds." |
| `LinkLost`, `LinkBack` | normal / low | "Detector lost." "Detector back." |
| `GpsLost` | low | "No GPS." |

Rules (all enforced and tested in `CarAlertPolicy`):
1. Every cue is at most 5 words and one sentence. No reading of lists, names, notes or summaries while driving; the summary is on screen only.
2. Confirmations (the user just asked for something) always speak, at most one per second.
3. Other cues: at least 8 s between any two, at most 6 per minute, the same kind at most every 20 s (`Hotspot`) / 60 s (`TooFast`, `GpsLost`) / 30 s (link). A lower-priority cue arriving inside the gap is **dropped, not queued** (a late hotspot cue is worse than none).
4. A `Hotspot` that would be spoken while a confirmation was spoken < 3 s ago is dropped too.
5. Muted (`CarCommands.setMuted`) is the **app-wide mute** of the phone (`SurveyCommands.setMuted` → `AudioOutputs.setAllMuted`, see [SOUND_PROFILES.md](SOUND_PROFILES.md#mute)): ticks, routine and alarm speech, alarm tones and haptics, on the phone and the watch, and the car cues. It is the very same state as Live's long-press, the menu, the notification, PiP and the watch, so muting in the car shows as muted everywhere and vice versa. It is not persisted (the app starts unmuted) and the car core only mirrors it (`CarEngineFacts.muted` → `CarSurveyState.muted`). Visual alarms stay: the car screen's alarm banner still shows, and while muted a persistent "Muted: alarms are silent too" banner with a one-tap Unmute sits under the top bar (same wording as Live). The top-bar speaker button toggles it; the Android Auto screens have no mute control.
6. The core only produces `CarCue` values; the host turns them into text with `CarPhrases.text(cue, SpeechLanguage)` (en/cs/sk, in `:core:car`) and speaks them through the existing `AudioPort.speakGuidance(GuidanceSpeech.Phrase(...))` (REQUESTED priority, never over an alarm). Android Auto may speak the same phrases through the car's own audio focus instead.

Voice "mark a spot": the phone's existing voice input/headset button path calls `markSpot()`; no new recogniser. (Headset/earbud button mapping stays in the voice agent's area.)

## Safety (driver distraction)

`MotionLock` is a small pure state machine. The phone is *locked* when not in passenger mode and the windowed speed has been ≥ 10 km/h (3 m/s); it unlocks after 3 s below 7 km/h. While locked the car screen offers only: Start/Stop (Stop always), Mark spot, mute, and read-only large values. Hidden or disabled while locked: summary details, export, settings, drive list, pin list, text fields (no keyboard ever on the car screen), any dialog except the confirmation of `start(replaceRunningRecording)` (which is only offered while *not* moving). Passenger mode (`CarCommands.setPassenger`, persisted, off by default, switch on the car screen only while not moving, or in Settings > Car mode) lifts the lock, shows the full summary and the export actions, and keeps voice cues as the user set them. A lock never blocks the engine's alarms, Stop, or Mark spot. Android Auto relies on the Car App Library's own template and driving restrictions and uses `CarSurveyState.locked` only to decide whether to offer non-essential actions.

## Auto-enter suggestion (ask, never force)

`CarContextDetector` (pure, fed by the host) raises `CarSuggestion` when: the car-connection signal is true (Android Auto connected via `CarConnection`, or a car Bluetooth audio device the user picked in Settings > Car mode) **or** the windowed speed has been > 25 km/h for 60 s, *and* the detector is connected, *and* the suggestion was not dismissed in the last 30 min / 3 times today / "never" chosen. The phone shows a calm banner "Looks like you are driving. Open car mode?" (Open / Not now / Never). It never starts a drive or changes screens by itself. Implemented signals: an Android Auto projection (`androidx.car.app` `CarConnection`, no permission; a host that cannot be asked counts as "not connected"), the phone in car UI mode (`UiModeManager`), and the speed rule. A car **Bluetooth** device is deliberately *not* used: it would need `BLUETOOTH_CONNECT`, which the app asks for only where a feature uses it. Dismissals ("Not now" at most 3 per 24 h, 30 min snooze; "Never") persist in the UI prefs.

## Export and coverage

- **GPX**: track (with the app's radiation extension) + waypoints for hotspots and revisit pins (`GpxWriter`).
- **KML**: the track coloured by dose, hotspot and pin placemarks (`KmlWriter`).
- **CSV**: one row per 1 Hz sample (`CsvWriter`) plus a binned CSV (`DriveBinsCsv`: bin start/end, lat/lon, distance, speed km/h, cps, µSv/h, too_fast).
- **Safecast-style (bGeigie) log**: `$BNRDD` records written with `BgeigieLogReader.withChecksum`, round-trip tested through `BgeigieLogReader.read`. Safecast converts the CPM field with the bGeigie Nano's 334 CPM per µSv/h. A RadiaCode/other detector's count rate is therefore **not** written as raw cps × 60: the field holds `CPM = doseRate (µSv/h) × 334`, i.e. the *dose-equivalent* count a bGeigie Nano would report, so the Safecast map shows the same µSv/h as FieldTick. The file header comment says `# FieldTick, CPM derived from µSv/h at 334 CPM per µSv/h` and the export sheet says so ("Safecast format; counts converted from dose rate"). Records use the 1 Hz samples' 1-minute rolling CPM (the bGeigie field is "counts in the last minute"), 5-second count and running total; GPS-void samples are written with the `V` flag. Upload to Safecast stays a manual user action (nothing is sent).
- **Coverage**: a drive session (marked by a `drive` session event written at its start) is covered with *corridor* parameters instead of the walking footprint: footprint radius 10 m (a 20 m wide road strip), full radius up to 80 km/h, shrinking to 40 % at 120 km/h, nothing above that, 150 m jump limit, 20 m accuracy limit (`CoverageParams.DRIVE`). `CoverageRepository.catchUp` picks the params per session. The walking defaults (nothing at ≥ 3.5 m/s) are unchanged for every other session. The heat map is filled from the `samples` table already, so drives appear there with no change.

## Settings (`SettingsRegistry`, group "Car mode")

UI prefs (`SettingsRegistry` descriptors, set on the car screen's Options and passenger/mute switches, not in Settings): `carBinDistanceM` (25), `carTooFastKmh` (50), `carVoiceCues` (on), `carSuggestEnter` (on), `carPassenger` (off), `carSuggestNever`, `carSuggestDismissals`, `carTheme` (dark; light; auto = same as the app; migrated from the earlier `carAlwaysDark` switch: on = dark, off = auto). An explicit dark or light car theme beats the app's appearance setting and sunlight mode, and a sun/moon button in the top bar flips between light and dark with one tap (also under the motion lock). The car screen never overrides the window brightness: it stays the phone's own (auto) brightness, which at night is usually lower than any fixed value the app could pick.

## What Android Auto must not do

- Never start its own survey, connect a detector, or call `EngineCommands` directly: only `CarSurveyController` / `CarCommands`.
- Never read or announce hotspot lists, summaries, notes or finds (screen text in a template is not for reading while driving, and rule 1 applies to every front-end).
- Never offer `start(replaceRunningRecording = true)`, export, settings, or any text input.
- Never mark anything automatically: `markSpot()` is always a deliberate user action.
- Never subscribe to its own location; the position comes from the engine's fix inside the core.

## Contract (what to compile against)

Implemented in `core/car/src/main/kotlin/app/fieldtick/car/CarContract.kt` (this block is a summary; the file wins):

```kotlin
interface CarCommands {
    fun start(replaceRunningRecording: Boolean = false): CarStartResult   // Started / Blocked(CarStartBlock)
    fun stop()
    suspend fun markSpot(): MarkSpotResult                                // Saved(pinId) / NoPosition / NotDriving
    fun setMuted(muted: Boolean)
    fun setPassenger(passenger: Boolean)
    fun dismissSummary()
}
interface CarSessionHub : CarCommands { val state: StateFlow<CarSurveyState> }
```
`CarSurveyState` (immutable): `phase`, `startBlock`, `level: AlarmLevel` (the engine's alarm level, unfiltered), `sessionId` (while driving and in the summary; what the exports read), `doseRateMicroSvH: Double?` (null = no live reading), `speedKmh: Int?`, `tooFast`, `linkLost`, `gpsLost`, `distanceM`, `durationMs`, `hotspotCount`, `revisitCount`, `hotspotActive`, `lastHotspot`, `muted`, `passenger`, `locked`, `summary: DriveSummary?`. Formatting of the dose value (unit, decimals) is the front-end's job and follows the app's dose unit setting.

## Android Auto

Owner: the `android-auto` work. Code: `app/src/main/kotlin/app/fieldtick/carapp/` (inside `:app`, not a separate module: the service has to run in the app's process next to the survey service and the hub, and an Auto module cannot depend on `:app`; the screens only use `:core:car` through `CarSessionHub`). Research date: 2026-12-26/27, sources linked at the end of this section.

### Which Play category can a radiation monitor honestly use?

The Android for Cars App Library (`androidx.car.app`) is open only to these categories on Google Play: **Navigation, Point of interest (POI), Internet of things (IoT), Weather** (plus Media, Messaging and Calling through their own APIs, and parked categories such as Games). Each category has its own quality checklist, and Play reviews every car-enabled artifact against it (blocking on open testing and production, non-blocking on closed testing, none on internal testing).

| Category | Fits FieldTick? |
|---|---|
| Navigation | No. FieldTick does not route; "navigate to" is a bearing arrow. |
| POI | No. It is for finding parking, charging, fuel. A find map is not that, and POI apps are expected to offer search/booking flows. |
| Weather | No. Weather = forecasts and imminent weather alerts for the location or route. A radiation level is not weather (and the quality rules ban unrelated notifications). |
| Media / Messaging / Calling | No. |
| **IoT** | **Closest honest fit**: "enable users to take relevant actions on connected devices from within the car". |

**Decision: IoT** (`androidx.car.app.category.IOT`). Rule IT-1 of the car quality checklist lets an IoT app, while driving: (1) **view the current state of devices**, (2) **simple one-touch on/off functions**, (3) **notify about an event** at another location. It forbids setup of any kind (selecting devices), creating/modifying/reordering, and fine-grained control. Mapping:

| IT-1 | FieldTick |
|---|---|
| View state of a device | The connected detector: dose rate, level in words, link state, last alert |
| One-touch on/off | **Start / Stop survey** (the drive recording of the shared core), **Mark spot** (one touch, no input) |
| Notify about an event | The existing alarm notification extended for the car (warning and worse only) |
| Not allowed while driving | Connecting a detector, choosing a detector, settings, export, summaries, hotspot lists, any text input: all stay on the phone (`CarStartResult.NeedsPhone` shows "Connect a detector in FieldTick on the phone first. Look at the phone only when it is safe.", rule VI-1) |

**Risks (be honest in the Play submission).** (1) Every IoT example Google gives is a home device; a handheld gamma detector in the car is an unusual "device". A reviewer may say it is not an IoT app and reject the car form factor. Mitigation: the listing and the review notes describe it as "a connected detector you control and monitor from the car", use the IoT wording of IT-1 only, and the Auto part is opt-in at the Play Console level (the phone app is unaffected if the form factor is declined: remove the `com.google.android.gms.car.application` meta-data and the build still works). (2) The quality bar is strict: no animation, no auto-scrolling text, max 5 templates per task, buttons answer within 2 s, 10 s launch, contrast, light/dark, notifications only when relevant (IN-1). (3) The category is a Google decision made at review, not something the manifest can guarantee. There is no category for "dosimeter/measurement", and we do not claim one; if IoT is refused, the fallback is to ship without the car form factor (car mode stays on the phone) rather than use a category that is not true (Navigation/POI/Weather would be misdeclaring).

Not a certified dosimeter, no health claims, no navigation or driving advice: the car text only states values ("0.31 µSv/h", "High").

### Design

Templates only (the library renders everything; no custom drawing, no `Surface`): `PaneTemplate` home, `ListTemplate` alerts, `MessageTemplate` "use the phone". GridTemplate (the docs' IoT sample) needs an image per item; a pane with text rows shows the value larger and fits one device.

```
Home (PaneTemplate)  header: FieldTick | [Alerts]
  Dose rate     0.31 µSv/h              (colour by level)
                High · rising
  Detector      Survey 12 min | Connecting… | No data | Connection lost | Not connected
  Last alert    12:41 · High: …         | None
  [Start survey / Stop survey]  [Mark spot]
Alerts (ListTemplate)   snapshot of the last alerts of this process, newest first
Use the phone (MessageTemplate)  reason-specific text (no detector, recording running, location)
```

Task depth: Home (1) → Alerts or Use-the-phone (2): never more than two of the host's five steps.

**Refresh rules (what the host counts as a "step").** A new template is a *refresh* (not counted) when title, row count and each row *title* (without spans) are unchanged (PaneTemplate, GridTemplate, ListTemplate reference pages). So the home screen's row titles are constant ("Dose rate", "Detector", "Last alert") and everything that changes is row text or action titles; the level is also given by a colour span, which never changes the text structure. `CarRefreshGate` additionally limits the rate: state changes go out after ≥ 1 s, a changed number after ≥ 3 s, an unchanged view never; a 10 s tick lets a vanished survey age out. The alerts list does not live-update (a changing row count would use steps): it is a snapshot taken when opened. Tests assert these properties (`CarScreensTest`, `CarLogicTest`).

**Data.** `CarSurveyPort` (interface) is what the screens read. `HubCarSurveyPort` maps `CarSessionHub`/`CarSurveyState` (the shared core, above). `CarSurveyPorts` hands it `AppGraph.carSession` with the dose in the user's unit (the unit follows the display setting). The Auto app follows the rules of "What Android Auto must not do": only hub commands, never `start(replaceRunningRecording = true)`, no summaries or lists read out, no own location.

**Alerts.** `CarAlertSink` (in the engine's `CompositeIntegrationSink`) keeps the last 20 raised/escalated/cleared alarm events in memory for the list. Notifications: the *existing* alarm notification gets a `CarAppExtender` (`CarNotifications`, called from `AndroidAlarmNotifier`), so there is no second notification and no extra sound. `CarAlertGate`: notices never go to the car; warning, connection lost and danger go to the notification centre; a pop-up (importance HIGH) only for an escalation or after 60 s, at most 10 an hour (IN-1: only what the driver needs). The extender is ignored when no car is connected.

**Manifest.** `FieldTickCarAppService` (exported, intent filter `androidx.car.app.CarAppService` + category `androidx.car.app.category.IOT`), `androidx.car.app.minCarApiLevel = 7` (the `Header` API of the pane/list templates; Android Auto hosts auto-update through Play), `com.google.android.gms.car.application` → `res/xml/automotive_app_desc.xml` (`<uses name="template"/>`). Host validation: `ALLOW_ALL_HOSTS_VALIDATOR` only when the app is debuggable (the DHU is not on Google's list); release builds use the library's host allowlist resource (`hosts_allowlist_sample`, which the library ships with the digests of Google's hosts). No new permission: the library adds none we need, and the car app never asks for any (permissions stay on the phone, VI-1). Not included: `app-projected`, `app-automotive` (Android Automotive OS is out of scope; it needs its own track, screenshots and a `uses-feature automotive`).

**Distribution/licensing.** `androidx.car.app:app` 1.8.0 (stable; 1.9.0 is alpha), Apache-2.0 (already allowed by licensee), `androidx.car.app:app-testing` is test-only. It is plain AndroidX, no Play services, so the sideload and F-Droid-style builds are unaffected and work with Android Auto the same way (Android Auto hosts apps from any source when the user enables unknown sources in the Android Auto developer settings; on the Play build no setting is needed). Play: add Android Auto as a form factor (Play Console > Advanced settings > Form factors), release a build with the car app to a testing track first; closed testing reviews non-blocking, open testing and production blocking. Details: `docs/RELEASING.md`.

### Testing

Unit tests (Robolectric + `androidx.car.app.testing`, no head unit needed; only in builds with Android Auto, the sideload default): `./gradlew :app:testDebugUnitTest --tests "app.fieldtick.carapp.*"`.

Desktop Head Unit (manual, needs the Android SDK "Android Auto Desktop Head Unit Emulator" package and a phone with Android Auto):

1. Phone: Settings > Apps > Android Auto > tap "Version" 10 times > developer mode; in its overflow menu choose "Start head unit server", and in the developer settings enable "Unknown sources" for sideloaded builds (needed for the sideload APK, not for Play builds).
2. `adb forward tcp:5277 tcp:5277` (or `adb -s <serial> forward tcp:5277 tcp:5277` with several devices).
3. `cd $ANDROID_SDK_ROOT/extras/google/auto && ./desktop-head-unit` (macOS/Linux; `--usb` for DHU 2.x accessory mode). FieldTick appears under the Android Auto launcher's "more apps".
4. DHU console: `restrict all` (simulates driving), `night` / `day`, `focus video off`, `screenshot /tmp/a.png`, `tap x y`, `dpad ...` (rotary), `sleep`. Enable "Enable debug overlay" in Android Auto developer settings to see the step counter.
5. Use the built-in simulator detector on the phone to get values; check logcat for `CarApp` errors (`adb logcat | grep CarApp`).

Things only the DHU/real head unit can verify (listed in the report): foreground-service start from the car (next paragraph), the exact look of the colour spans, notification pop-up and tap behaviour, the Play review itself.

**Foreground-service start from the car.** Android Auto never starts the detector survey or its foreground service (a drive needs a detector the phone already connected; `NO_DETECTOR` means "use the phone"), so the question of starting a location foreground service from a background app does not arise. What the DHU must still confirm: the car service binding does not itself make the process stay alive across a long drive (the survey's own foreground service does that).

### Sources

- developer.android.com/training/cars/apps (library overview, supported categories) and /apps/iot, /apps/library/set-up-project (manifest, `minCarApiLevel`), /apps/library/template-restrictions (5 steps, refreshes), /apps/auto (`automotive_app_desc.xml`), /distribute (Play opt-in, review by track), /testing/dhu (DHU commands)
- developer.android.com/docs/quality-guidelines/car-app-quality (IT-1, IN-1, VI-1, AC-1, DR-1..3, SA-1, ST-1, VD-1, TH-1)
- developer.android.com/reference/androidx/car/app/model/PaneTemplate, GridTemplate, ListTemplate (refresh conditions)
