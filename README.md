# FieldTick

FieldTick is a hands-free Android and Wear OS companion for supported radiation detectors. It includes drivers for **RadiaCode** gamma spectrometers (RC-101, 102, 103, 103G and 110) and many other Geiger counters and spectrometers, connected over Bluetooth LE, Classic Bluetooth SPP, USB OTG, LAN/Wi-Fi or audio input. It is built for radiation prospecting: you carry the detector on a stick, the phone stays in your pocket, ticks and speech go to your earbuds, and the watch shows the reading and vibrates on alarms.

I don't like AI slop content in apps and websites, and I believe AI should be used responsibly.

> [!WARNING]
> **Pre-release.** FieldTick uses simulator, emulator and protocol-fixture tests, but comprehensive physical-detector validation is still pending. Don't rely on it for your safety. Read the [safety notice](#safety-notice) before using it.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/readme/hero-dark.png">
    <img src="docs/screenshots/readme/hero-light.png" alt="FieldTick on a phone (Live, Map, Spectrum, Finds) and on a Wear OS watch" width="900">
  </picture>
</p>

## Screenshots

| | | |
|:---:|:---:|:---:|
| <img src="docs/screenshots/readme/phone-live.png" alt="Live screen, calm" width="260"> | <img src="docs/screenshots/readme/phone-live-hotspot.png" alt="Live screen with a hotspot alarm, dark theme" width="260"> | <img src="docs/screenshots/readme/phone-map.png" alt="Map with own track, finds and the Žhavá místa layer" width="260"> |
| **Live**: dose rate, × background, σ, trend | **Hotspot**: significance-based alarm (dark theme) | **Map**: own track and finds, Žhavá místa layer |
| <img src="docs/screenshots/readme/phone-spectrum.png" alt="Spectrum of a uraninite sample with U, Th and K line markers" width="260"> | <img src="docs/screenshots/readme/phone-spectrum-hint.png" alt="Isotope hint card, dark theme" width="260"> | <img src="docs/screenshots/readme/phone-rock-result.png" alt="Standard rock measurement result" width="260"> |
| **Spectrum**: peaks and U/Th/K line markers | **Isotope hint**: indicative U/Th/K fractions | **Rock measurement**: counted until settled |
| <img src="docs/screenshots/readme/phone-finds.png" alt="Finds leaderboard" width="260"> | <img src="docs/screenshots/readme/phone-session.png" alt="Session detail with dose-rate chart and map" width="260"> | <img src="docs/screenshots/readme/card-find.png" alt="Shareable find card" width="260"> |
| **Finds**: a fair leaderboard across detectors | **Session**: chart, hotspots and track | **Find card**: ready to share, place blurred |
| <img src="docs/screenshots/readme/phone-detector.png" alt="Detector details with the firmware card, dark theme" width="260"> | <img src="docs/screenshots/readme/phone-settings.png" alt="Settings" width="260"> | <img src="docs/screenshots/readme/phone-live-cs.png" alt="Live screen in Czech" width="260"> |
| **Detector details**: firmware and diagnostics | **Settings** | **Čeština**: English, Czech and Slovak UI |

| | | | |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/readme/watch-live.png" alt="Watch: live dose rate" width="190"> | <img src="docs/screenshots/readme/watch-actions.png" alt="Watch: actions" width="190"> | <img src="docs/screenshots/readme/watch-alarm.png" alt="Watch: warning alarm" width="190"> | <img src="docs/screenshots/readme/watch-tile.png" alt="Watch tile" width="190"> |
| **Watch**: live value and gauge | **Actions**: mark find, mute, measure | **Alarm**: own vibration per level | **Tile** |
| <img src="docs/screenshots/readme/watch-face.png" alt="Watch face: analog dial with a dose-rate gauge, a session-dose gauge and a status slot" width="190"> | <img src="docs/screenshots/readme/watch-face-alarm.png" alt="Watch face during a warning alarm" width="190"> | | |
| **Watch face**: minimal dial, three live complications — rate gauge, dose gauge, status | **Watch face**: an alarm colors the gauge and says so | | |

<sub>Rendered from the app's own UI code with demo data (`./gradlew readmeScreenshots`, refreshed on every release). The map background in these images is a stand-in drawing: the app shows real OpenFreeMap / ČÚZK map tiles.</sub>

## Features

- **Connection** to a supported detector over Bluetooth LE, Classic Bluetooth SPP, USB OTG serial/bulk, LAN/Wi-Fi TCP or HTTP, or audio input. Transports use their appropriate reconnect and permission behavior. If data stops, a watchdog alarms after 5 s (warning) and 15 s (connection lost), so a silent link never looks like "all clear". A foreground service keeps it running with the screen off.
- **Live screen** in Material 3 Expressive style:
  - dose rate (µSv/h) or count rate (cps);
  - × background and σ above background;
  - trend and history chart;
  - sunlight mode and glove mode.
- **Prospecting tools:**
  - background capture;
  - significance-based hotspot detection;
  - rock measurement that counts until the result is statistically settled;
  - a leaderboard to compare finds fairly between detectors.
- **Audio:**
  - Geiger-style ticks and a hotter/colder pitch accent;
  - spoken readings and alarms in English, Czech or Slovak;
  - an earbud tap announces the current reading.
- **Alarms:**
  - absolute dose-rate ladder;
  - relative-to-background and hotspot alarms;
  - session dose, battery and connection alarms;
  - mirrors the detector's own alarms when the driver provides them.
  - Hysteresis stops alarms flapping near thresholds. DANGER and CONNECTION LOST always come back after you acknowledge them.
- **Wear OS app:**
  - live value and gauge;
  - a distinct vibration pattern per alarm;
  - a guard that alarms when the phone goes silent;
  - watch actions: announce, mute, mark find, set background, find my detector;
  - a custom watch face: a minimal analog dial whose three slots are live complications — a dose-rate gauge, a session-dose gauge and an alarm/status readout. The face ships with the app and uses the same complication providers that stock watch faces (including Samsung's) can be configured with, so a stock face and the custom face never disagree about a value.
- **Map:**
  - GPS track and heat grid;
  - finds with photos;
  - offline map regions;
  - navigate back to a find;
  - read-only community layers on the same map: [Žhavá místa](https://www.zhavamista.cz) places, routes and stations, and [Safecast](https://safecast.org) volunteer readings (bGeigie drives), with one near-me list, search and detail sheet across both.
- **Spectrum:**
  - live and saved spectra;
  - isotope markers;
  - an *indicative* K / U / Th hint.
- **Export and sharing:**
  - RadiaCode `.rctrk` track and spectrum XML, N42, CSV, GPX, KML, GeoJSON;
  - shareable "find cards";
  - coordinate blurring for public sharing.
- **Backup, no account setup:** one ZIP with sessions, finds, photos and settings.
  - *Share backup…* hands it to any app: Google Drive, Nextcloud, e-mail.
  - *Save to…* writes it to a file you pick (local storage or a cloud provider's folder).
  - *Automatic backup* drops a new ZIP into a folder you pick, daily and/or after each session, and keeps the newest ones.
  - A reminder appears when the last backup is getting old. *Restore from file…* works with files in Google Drive too.
- **Share / Open-With Import Hub:** share or open FieldTick backup ZIPs, RadiaCode tracks (`.rctrk` TSV/JSON), spectrum XML (RadiaCode/BecqMoni and ANSI N42.42), detector settings snapshots (`.fieldtick-settings.json`), app settings (`.fieldtick-app-settings.json`), detector configs (`fieldtick.detector-config`), and photos directly into FieldTick with safe content sniffing and previews. See [docs/IMPORT_FORMATS.md](docs/IMPORT_FORMATS.md).
- **Integrations (opt-in):** stable **v1** JSON contract for automation and dashboards.
  - Local Android Broadcast API for Tasker, MacroDroid, Automate, and Home Assistant Companion ([`docs/integrations/BROADCAST_API.md`](docs/integrations/BROADCAST_API.md)).
  - MQTT (3.1.1 / 5.0, TLS / custom CA / SHA-256 pinning, Keystore-encrypted credentials) with Home Assistant auto-discovery ([`docs/integrations/MQTT.md`](docs/integrations/MQTT.md)).
  - Full v1 JSON Schema and privacy guarantees ([`docs/integrations/SCHEMA.md`](docs/integrations/SCHEMA.md)). Serials and coordinates are excluded unless opted in; finds are off by default.

> **Detector scope:** FieldTick adds only field measurement detectors. GamaOko stationary monitors are not included as detector drivers; their public readings remain available through the read-only Žhavá místa community layer.

<!-- supported-detectors:begin -->
## Supported detectors

Generated from metadata beside the production drivers; do not edit this section manually. Run `./gradlew generateSupportedDetectors` after changing a driver or its metadata. Simulator entries are identified separately and are not hardware validation. Status describes driver maturity; developer-mode visibility is controlled separately by the app. Every entry has a documentation link or an explicit note explaining the missing link. Drivers sharing a transport and guide are grouped so the transport is shown once.

### [Atom (AtomFast / AtomSwift / AtomTag)](docs/drivers/ATOM.md)

- **Transport:** Bluetooth LE (BLE GATT)
- **Status:** Supported; read-only
- **Implemented:** Live count rate and device dose rate; Accumulated dose, battery and temperature; Diagnostics and firmware information
- **Limitations:** Read-only: no spectrum, alarms, time sync or settings writes. The pulse count rate is indicative and hardware testing is still pending.
- **Attribution:** OpenRadiation (Apache-2.0), ble2mqtt and atomfast-esp32 (MIT). See [NOTICE](NOTICE).

### [USB serial (USB OTG)](docs/drivers/USB_TRANSPORTS.md)

#### Atom Spectra (shproto)

- **Status:** Experimental
- **Implemented:** Live count rate; Gamma spectra and spectrum reset; Optional temperature, diagnostics and firmware information
- **Limitations:** Experimental: FTDI FT232R is a shared USB bridge and is never auto-claimed; sensitivity is an uncalibrated placeholder and physical hardware validation is pending.
- **Attribution:** FieldTick Kotlin code (Apache-2.0); VibeEngineering-LLC/atomspectra-esp32 protocol facts (MIT). See [NOTICE](NOTICE).

#### GQ GMC

- **Status:** Experimental; read-only
- **Implemented:** Live count rate and interval counts; Diagnostics and firmware information
- **Limitations:** Experimental and read-only: CH340 is a shared USB bridge and is never auto-claimed; dose rate is derived from the device tube profile and physical hardware validation is pending.
- **Attribution:** FieldTick Kotlin code (Apache-2.0), mik3y/usb-serial-for-android (MIT), and GQ Electronics LLC protocol facts. See [NOTICE](NOTICE).

#### Rad Pro

- **Status:** Experimental; read-only
- **Implemented:** Live count rate and interval counts; Diagnostics and firmware information
- **Limitations:** Experimental and read-only: generic USB bridges are never auto-claimed; dose rate is derived from the reported tube sensitivity and physical hardware validation is pending.
- **Attribution:** FieldTick Kotlin code (Apache-2.0), mik3y/usb-serial-for-android (MIT), and Gissio/radpro protocol facts (MIT). See [NOTICE](NOTICE).

### [Audio input](docs/drivers/AUDIO_INPUT.md)

- **Transport:** Audio input (Android AudioRecord; wired pulses, microphone or USB audio interface)
- **Status:** Experimental
- **Implemented:** Wired and acoustic pulse counting with dead-time correction and uncertainty; Interval counts and pulse events; Pulse-height spectra and spectrum reset with user calibration; Diagnostics and DSP version information
- **Limitations:** Experimental: requires audio permission and a foreground microphone service; acoustic counts are approximate and spectra require calibration.
- **Attribution:** Original FieldTick Kotlin code (Apache-2.0); third-party projects were used for facts only. See [NOTICE](NOTICE).

### [LAN / Wi-Fi (HTTP polling)](docs/drivers/LAN_TRANSPORTS.md)

#### Generic JSON HTTP detector

- **Status:** Experimental; read-only
- **Implemented:** Live count rate; Optional dose rate, battery and temperature from JSON fields; Diagnostics and firmware information
- **Limitations:** Experimental and read-only: the registered default is only a convenience template for a top-level `cpm` field at `http://127.0.0.1/status.json`, not vendor auto-detection; custom endpoints require a configured driver profile, and readings depend on network availability.
- **Attribution:** FieldTick Kotlin code (Apache-2.0). See [NOTICE](NOTICE).

#### uRADMonitor

- **Status:** Experimental; read-only
- **Implemented:** Live count rate; Temperature, diagnostics and firmware information
- **Limitations:** Experimental and read-only: HTTP polling has a 20 second minimum period, dose rate is estimated from CPM, and physical hardware validation is pending.
- **Attribution:** FieldTick Kotlin code (Apache-2.0); uRADMonitor protocol facts. See [NOTICE](NOTICE).

### [KC761 (A / B / C / CN)](docs/drivers/KC761.md)

- **Transport:** Bluetooth LE (BLE GATT), LAN / Wi-Fi (TCP)
- **Status:** Experimental; read-only
- **Implemented:** Live count rate and device dose rate; Battery, temperature, diagnostics and firmware information; On-demand gamma spectra when calibration is available
- **Limitations:** Experimental and read-only: BLE requires MTU 185 or greater; LAN requires network access; the advertised name, service UUID and hardware behavior need confirmation; no writes, resets, alarms or time sync.
- **Attribution:** GImDX/kc761-ha (MIT) and vendor manual facts. See [NOTICE](NOTICE).

### [MultiGeiger](docs/drivers/MULTIGEIGER.md)

- **Transport:** Bluetooth LE (BLE Heart Rate service)
- **Status:** Supported; read-only
- **Implemented:** Live CPM-derived count rate; Tube-specific estimated dose conversion; Diagnostics and firmware information
- **Limitations:** Read-only BLE Heart Rate service; no device dose rate, spectrum, alarms or writes. BLE must be enabled in the MultiGeiger firmware and hardware testing is pending.
- **Attribution:** ecocurious2/MultiGeiger (GPL-3.0, facts only). See [NOTICE](NOTICE).

### [Open Gamma Detector](docs/drivers/USB_TRANSPORTS.md)

- **Transport:** USB serial (USB CDC)
- **Status:** Experimental
- **Implemented:** Live count rate and interval counts; Gamma spectra and spectrum reset; Diagnostics and firmware information
- **Limitations:** Experimental: generic RP2040 CDC devices are never auto-claimed; sensitivity is an uncalibrated placeholder and physical hardware validation is pending.
- **Attribution:** FieldTick Kotlin code (Apache-2.0); OpenGammaProject/Open-Gamma-Detector protocol facts (GPL-3.0). See [NOTICE](NOTICE).

### [RadiaCode (RC-101/102/103/103G/110)](docs/drivers/RADIACODE.md)

- **Transport:** Bluetooth LE (BLE GATT), USB bulk (vendor interface)
- **Status:** Supported
- **Implemented:** Live count rate, dose rate and accumulated dose; Spectra, resets, alarms, sound, vibration, display and locator controls; Time sync, diagnostics, firmware information, registers and settings backup
- **Limitations:** BLE GATT and USB bulk; some model sensitivity data are assumptions, physical hardware verification remains pending, and firmware updates remain with the vendor app.
- **Attribution:** cdump/radiacode and 303Bryan/ha-radiacode (MIT). See [NOTICE](NOTICE).

### [RadiaCode simulator](docs/drivers/RADIACODE.md)

- **Transport:** Loopback BLE GATT (simulated; no hardware)
- **Status:** Supported (simulator)
- **Implemented:** The RadiaCode protocol pipeline used by the hardware driver; Developer and onboarding simulations
- **Limitations:** Simulated data only; it does not validate a physical detector or its firmware.
- **Attribution:** FieldTick simulator. See [NOTICE](NOTICE).

### [Raysid](docs/drivers/RAYSID.md)

- **Transport:** Bluetooth LE (BLE GATT)
- **Status:** Supported
- **Implemented:** Live count rate and device dose rate; battery, charging and temperature; Compressed spectra, spectrum and dose resets, device alarms, sound and vibration; Diagnostics, firmware information and RSSI; optional experimental reads
- **Limitations:** BLE GATT only; accumulated dose and some raw/version reads require experimental opt-in, and hardware verification items remain in RAYSID.md.
- **Attribution:** LuRaCs RaysidClient (BSD-3-Clause), nullt3r/raysid-client (Apache-2.0), and manufacturer, GPL and unlicensed protocol facts. See [NOTICE](NOTICE).

### [Safecast bGeigie](docs/drivers/BGEIGIE.md)

- **Transport:** Bluetooth LE (BLE GATT)
- **Status:** Supported; read-only
- **Implemented:** Live CPM-derived count rate and exact five-second counts; Device GPS position, diagnostics and firmware information
- **Limitations:** Read-only BLE; dose rate is derived and labelled estimated, void counts are skipped, current bGeigieCast firmware disables BLE, and hardware testing is pending.
- **Attribution:** OpenRadiation (Apache-2.0) and Safecast protocol facts (no licence file). See [NOTICE](NOTICE).

### [ScintiCore](docs/drivers/SCINTICORE.md)

- **Transport:** Bluetooth LE (BLE GATT, WIM), USB serial (DPU UART, without the WIM)
- **Status:** Experimental
- **Implemented:** Live count rate, device dose rate and exact one-second counts; Battery and temperature; 4096-channel spectra, chunked transfer and spectrum reset; Sound/vibration control (mode-dependent), settings backup, confirmed energy-calibration restore; BLE click stream, graceful power-off (WIM), diagnostics and firmware information
- **Limitations:** Experimental: implemented from the upstream ScintiCore_V1 spec but not yet validated on physical hardware. Firmware version/serial are not reported by either link and firmware updates are USB-only (not implemented in-app); the DPU's USB-C port serves an ASCII debug CLI, so the binary serial protocol needs a UART adapter; generic serial adapters are never auto-claimed; $SBR baud switching and $SED raw EEPROM writes are deliberately not exposed.
- **Attribution:** FieldTick Kotlin code (Apache-2.0); protocol facts from OK1GAL/ScintiCore_V1 documentation and firmware (see repository LICENSE). See [NOTICE](NOTICE).

### [ScintiCore simulator](docs/drivers/SCINTICORE.md)

- **Transport:** Loopback BLE GATT (simulated WIM protocol)
- **Status:** Experimental (simulator)
- **Implemented:** Simulated 1 Hz telemetry, config characteristics, MTU-paced chunked spectra, click stream and graceful power-off; Capability-gated app paths and developer tests
- **Limitations:** Simulated WIM BLE protocol only (the DPU serial mode has no built-in simulator); not hardware validation.
- **Attribution:** FieldTick simulator speaking the documented ScintiCore WIM GATT protocol. See [NOTICE](NOTICE).

### [Text-line Geiger](docs/drivers/USB_TRANSPORTS.md)

- **Transport:** Classic Bluetooth SPP, USB serial (USB OTG), Bluetooth LE (BLE GATT)
- **Status:** Experimental; read-only
- **Implemented:** Live count rate; Optional dose rate and interval counts from the configured profile; Diagnostics
- **Limitations:** Experimental and read-only: the user must select a preset or custom text protocol; unknown devices are never auto-claimed and behavior depends on the attached detector.
- **Attribution:** FieldTick Kotlin code (Apache-2.0); protocol facts from the configured detector vendor. See [NOTICE](NOTICE).

<!-- supported-detectors:end -->

## Safety notice

**FieldTick is not a certified dosimeter or a safety device.** It is provided "as is", without warranty of any kind (see [LICENSE](LICENSE)).

- **Readings can be wrong.** Readings, dose estimates, alarms and isotope hints come from a supported detector and from software that may contain bugs. Don't make safety decisions on them alone.
- **Alarms can fail.** Flat batteries, link drop-outs, Android killing the app, muted audio, a disconnected watch, or blocked notifications can all stop an alarm. Keep the detector's own alarm enabled where available; drivers that support device alarms can configure them as a backup.
- **Thresholds are user-defined.** The defaults are not regulatory limits.
- **Handle minerals properly.** Uranium and thorium minerals bring a hazard from radioactive dust and radon as well as from external radiation:
  - use appropriate PPE;
  - don't eat, drink or smoke while handling samples;
  - keep samples in sealed bags or containers, stored away from living spaces;
  - wash your hands afterwards.
- **Respect the law and the land.** Don't enter closed or private areas, protected areas, or open mine workings.
- **Share responsibly.** Don't publish small uranium or thorium occurrences. The [Žhavá místa rules](https://www.zhavamista.cz/ochrana-zhavych-mist) explain why. FieldTick keeps records private by default and blurs coordinates when sharing.

## Building

Requirements:
- JDK 21
- Android SDK with platform `android-37.2` and build tools 37

Steps:
1. Put your SDK path in `local.properties`, which is not committed:
   ```properties
   sdk.dir=/path/to/android/sdk
   ```
2. Build:
   ```sh
   ./gradlew build                 # everything: unit, Robolectric and screenshot tests, lint
   ./gradlew readmeScreenshots     # re-render the README screenshots (docs/screenshots/readme/)
   ./gradlew generateSupportedDetectors  # regenerate the Supported detectors section
   ./gradlew checkSupportedDetectors     # fail if that section is stale
   ./gradlew :app:assembleDebug    # phone app
   ./gradlew :wear:assembleDebug   # watch app (same applicationId, same signing key as the phone)
   ```

The **Supported detectors** section is generated from `driver-metadata.json` files kept beside the
production drivers. After adding or changing a driver, run `./gradlew generateSupportedDetectors` and
commit the README together with its metadata. CI runs the generator tests and `checkSupportedDetectors`,
so a stale section fails the build. See [Adding a detector](docs/drivers/ADDING_A_DETECTOR.md) for the
metadata format.

The app includes **detector simulators**: during onboarding choose "Try with simulator", or enable them in Settings › Diagnostics. They work without hardware and are not hardware-validation claims.

### Optional: direct Google Drive sync (advanced)

Backup works out of the box: Settings › Backup › *Share backup…* or *Save to…* lets you pick the Google Drive app (or any other), with no Google Cloud project or API setup.

If you want FieldTick to upload to Drive by itself in the background, you can build it with your own OAuth client. Create an OAuth client of type *Android* in your own Google Cloud project. Then add its client ID to `local.properties`:
```properties
fieldtick.drive.clientId=1234567890-abc123.apps.googleusercontent.com
```
[`core/drive/src/main/res/raw/drive_setup_guide.md`](core/drive/src/main/res/raw/drive_setup_guide.md) has the step-by-step guide. Only builds with a client ID show the *Advanced: direct Google Drive sync* section in Settings › Backup; without one it is hidden and nothing else changes.

## Project layout

| Module | Purpose |
|---|---|
| `core/detector`, `core/detector-testkit` | Vendor-neutral driver API, transports, capabilities and conformance tests |
| `core/detector-*`, `core/audiopulse-android` | Registered detector drivers and audio-input driver; see the generated list above |
| `core/protocol` | RadiaCode protocol, data decoding and simulator; an implementation detail of the RadiaCode driver |
| `core/signal`, `core/alarms` | Statistics (background, σ, hotspots, rock measurement, isotope hints) and the alarm engine |
| `core/audio`, `core/data`, `core/location`, `core/export`, `core/drive` | Audio and speech, database and settings, GNSS, file formats, optional Drive sync |
| `core/model`, `core/designsystem`, `core/wearbridge` | Shared models, theme, and the phone↔watch protocol |
| `feature/community` | Community-data layer shared by every source: `CommunitySource` interface, polite HTTP, cache, map layer, filters, near me, detail sheet |
| `feature/zhava`, `feature/safecast` | The Žhavá místa and Safecast sources (one interface each, registered in `app/ui/map/CommunitySources.kt`) |
| `feature/*` | Live, map, sessions and finds, spectrum, settings |
| `app`, `wear` | Phone app (engine, foreground service, navigation) and Wear OS app |
| `tools/screenshot-kit`, `tools/readme-composer` | README screenshot suite: test helpers and the image composer |
| `tools/readme-detectors` | Generates and checks the README's Supported detectors section from driver metadata |

[PLAN.md](PLAN.md) has the full design notes and implementation status. [docs/RELEASING.md](docs/RELEASING.md) explains releases, signing and the screenshots.

## Not affiliated

- FieldTick is an independent project. It is **not affiliated with or endorsed by Radiacode Ltd** (RadiaCode detectors), **IN-NEW** (Raysid detectors) or the authors of any other supported detector. Product names and trademarks are used only to identify compatible hardware.
- **FieldTick does not include, download or redistribute any vendor firmware.** It only *reads* firmware version information. Firmware updates are done with the manufacturers' official apps; FieldTick can hand the detector over to them. Updating firmware is at your own risk: an interrupted update can require manufacturer service, and changes may affect your warranty.
- It is **not affiliated with Žhavá místa** (Spolek Žhavá Místa z. s.) either. Their data is shown read-only with attribution and links to the original records. It is licensed by its authors (CC BY-NC) and is not redistributed in this repository.
- It is **not affiliated with or endorsed by Safecast** either. "Safecast" is a registered trademark of the Momoko Ito Foundation; FieldTick uses the name only to credit the data and never shows their logo.

## Community data sources

Both layers are off until you switch them on in **Map → Layers**, and only the sources that are switched on are credited in the map's attribution bar. Data is fetched read-only, without an account or API key. The app caches it, sends at most one request per second per server, and backs off on errors. Test fixtures are hand-made; no data from either service is stored in this repository.

| Source | Data | Licence and credit shown |
|---|---|---|
| [Žhavá místa](https://www.zhavamista.cz) | Places, routes, monitoring stations, spectra, photos | Content © its authors and the Žhavá místa community, CC BY-NC. Shown read-only with links to each original record. |
| [Safecast](https://safecast.org) ([api.safecast.org](https://api.safecast.org)) | Measurements in view (newest 1000 per area from the last 10 years), bGeigie drives on tap, drive search | [CC0](https://safecast.org/data/). Credited anyway: "Radiation data © Safecast contributors, CC0". |

Safecast counts per minute are converted to µSv/h only with the factors Safecast's own map export uses. That is 334 CPM per µSv/h for bGeigie drives, plus the listed legacy devices. Any other count rate is shown raw in cpm. The Safecast interpolated map tiles are **not** used: no policy for third-party apps could be found.

## Licence

FieldTick is licensed under the [Apache License 2.0](LICENSE).

The RadiaCode protocol implementation builds on [cdump/radiacode](https://github.com/cdump/radiacode) and [303Bryan/ha-radiacode](https://github.com/303Bryan/ha-radiacode), both MIT. [NOTICE](NOTICE) has the attributions for all supported drivers.

Map data and tiles are credited in the app:
- © OpenStreetMap contributors, OpenFreeMap / OpenMapTiles;
- ČÚZK and GKÚ orthophotos (CC BY 4.0);
- optional national terrain/LIDAR hillshade from ČÚZK, ÚGKK SR/Freemap, GUGiK, GeoBasis-DE/BKG, basemap.at
  and Lechner DEM25 (licences and coverage: `docs/LIDAR_SOURCES.md`);
- optional ČÚZK/GKÚ and global EOX Sentinel-2 satellite imagery, AWS Terrain Tiles and OpenTopoMap
  (sources, licences and offline terms: `docs/MAP_LAYER_SOURCES.md`).
