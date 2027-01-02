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

## Install

Download the APKs from the [latest release](../../releases/latest). Most phones: `fieldtick-phone-<version>-arm64-v8a.apk`. If it does not install ("app not compatible"; an old 32-bit or x86 device), use `fieldtick-phone-<version>-universal.apk`, which is larger. The watch app is `fieldtick-watch-<version>.apk`. [docs/RELEASING.md](docs/RELEASING.md#which-apk-do-i-download) has the details and the Google Play route.

## Feedback and bug reports

Found a bug, missing a feature, or own a detector FieldTick does not support yet? **[Open an issue on GitHub](https://github.com/mich41v4294/fieldtick/issues/new/choose)**. It is the best way to get a problem fixed and the easiest for me to keep track of.

[![Report a bug](https://img.shields.io/badge/GitHub-report_a_bug-d73a4a?logo=github)](https://github.com/mich41v4294/fieldtick/issues/new?template=bug-report.yml)
[![Request a feature](https://img.shields.io/badge/GitHub-request_a_feature-0e8a16?logo=github)](https://github.com/mich41v4294/fieldtick/issues/new?template=feature-request.yml)
[![Request a detector](https://img.shields.io/badge/GitHub-request_a_detector-1d76db?logo=github)](https://github.com/mich41v4294/fieldtick/issues/new?template=detector-request.yml)

- **In the app:** Settings › Help and feedback (also under About) opens the right form with your app version, phone model and detector model already filled in. After a crash, or under Settings › Diagnostics, **Report on GitHub** first saves a redacted bug-report ZIP to your Downloads folder, then opens the form; attach the ZIP by dragging it into the comment box or tapping "Paste, drop, or click to add files". The ZIP holds the connection log, counters and versions, but no locations, notes, names, photos or contact data; detector serials and Bluetooth addresses are replaced by codes.
- **Privacy:** reporting is optional and always started by you. The app sends nothing by itself; the form opens in your browser and needs a GitHub account. GitHub's own [privacy statement](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement) applies to what you post there, and issues are public, so look at the ZIP before attaching it.
- **Security problems:** do **not** post them in a public issue. Use the [private security advisory form](https://github.com/mich41v4294/fieldtick/security/advisories/new) described in [SECURITY.md](SECURITY.md).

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

<sub>Rendered from the app's own UI code with demo data (`./gradlew readmeScreenshots`, refreshed on every release). The map background in these images is a stand-in drawing: the app shows real OpenFreeMap / ČÚZK map tiles.</sub>

### Watch faces

<!-- BEGIN GENERATED: watch-faces -->
| Face | Previews |
|---|---|
| **FieldTick Chrono**<br>A Chrono dial: precise minute ticks and applied hour batons, three ring-gauge subdials (dose rate, battery, steps by default), a moon-phase window at 12, a date pill and solid flat hands with an accent seconds hand; an alarm rings the bezel in its level colour. Every subdial, the window, the hands, colours and font are yours to change. | <img src="docs/screenshots/readme/watch-face-analog.png" alt="FieldTick Chrono" width="150"> <img src="docs/screenshots/readme/watch-face-analog-alarm.png" alt="FieldTick Chrono with a warning alarm" width="150"> <img src="docs/screenshots/readme/watch-face-analog-night.png" alt="FieldTick Chrono in Night Mode" width="150"> |
| **FieldTick Digital**<br>The sporty activity face: a semi-bold time inside three thin, round-capped progress rings that hug the bezel, with the dose and the dose rate as two pills that show their units, and the alarm status badge at the top; all replaceable complications. The alarm colours the rim, and in ambient mode the rings shrink to hairlines and the time to an outline; seven fonts, six themes including Night red and amber. | <img src="docs/screenshots/readme/watch-face-digital.png" alt="FieldTick Digital" width="150"> <img src="docs/screenshots/readme/watch-face-digital-alarm.png" alt="FieldTick Digital with a warning alarm" width="150"> |
| **FieldTick Classic**<br>The refined digital face: a light, large time inside a precise tick ring with a double index at 12, the date as a quiet label, a hairline seconds track with a travelling accent dash, and complications as arc text along the bezel and a small pill. Every complication, the rim gauge and the alarm band are replaceable or removable; seven fonts, six themes including Night red and amber. | <img src="docs/screenshots/readme/watch-face-classic.png" alt="FieldTick Classic" width="150"> <img src="docs/screenshots/readme/watch-face-classic-alarm.png" alt="FieldTick Classic with a warning alarm" width="150"> <img src="docs/screenshots/readme/watch-face-classic-night.png" alt="FieldTick Classic in Night Mode" width="150"> |
| **FieldTick Minimal**<br>A calm face: a large light digital time, or twelve hairline indices and slim hands, with the date and two quiet complications along the bezel that disappear when empty. Every slot, font, colour and the alarm ring are yours to change. | <img src="docs/screenshots/readme/watch-face-minimal.png" alt="FieldTick Minimal" width="150"> <img src="docs/screenshots/readme/watch-face-minimal-alarm.png" alt="FieldTick Minimal with a warning alarm" width="150"> |
| **FieldTick Tactical**<br>A Material 3 Expressive field instrument: a 24 h compass bezel with a seconds marker, a big time, the dose rate as a gauge along the top edge, a dose pill, battery and steps circles and a status badge that blinks during an alarm, which also lights the whole rim. Olive, night-vision green, sand and red Night modes, analog hands as a preset, and every slot, font and colour changeable. | <img src="docs/screenshots/readme/watch-face-tactical.png" alt="FieldTick Tactical" width="150"> <img src="docs/screenshots/readme/watch-face-tactical-alarm.png" alt="FieldTick Tactical with a warning alarm" width="150"> <img src="docs/screenshots/readme/watch-face-tactical-night.png" alt="FieldTick Tactical in Night Mode" width="150"> |

<sub>The faces are bundled in the watch app and installed from its **Watch faces** page (Wear OS 6, one face at a time). Settings of every face: *Background*, *Theme* (Standard, Ice, Ember, Olive, Night red, Night amber; Tactical also Night vision and Desert sand), *Font* (Flex by default, System, Thin, Light, Condensed, Serif, Monospace), plus *Hands* on the Chrono face and *Time display* (digital or analog hands) on Minimal and Tactical; every complication slot can be changed or cleared. Rendered from the faces on a Wear OS emulator (`tools/wff-shots.sh`), framed by `./gradlew readmeScreenshots`.</sub>
<!-- END GENERATED: watch-faces -->

## Google Play listing

<!-- BEGIN GENERATED: store-gallery -->
<p align="center"><img src="https://github.com/mich41v4294/fieldtick/blob/store-assets/en-US/featureGraphic.png?raw=true" alt="FieldTick Google Play feature graphic" width="720"></p>

<p align="center">
  <img src="https://github.com/mich41v4294/fieldtick/blob/store-assets/en-US/phone/1.png?raw=true" alt="Google Play screenshot 1" width="150">
  <img src="https://github.com/mich41v4294/fieldtick/blob/store-assets/en-US/phone/2.png?raw=true" alt="Google Play screenshot 2" width="150">
  <img src="https://github.com/mich41v4294/fieldtick/blob/store-assets/en-US/phone/3.png?raw=true" alt="Google Play screenshot 3" width="150">
  <img src="https://github.com/mich41v4294/fieldtick/blob/store-assets/en-US/phone/4.png?raw=true" alt="Google Play screenshot 4" width="150">
  <img src="https://github.com/mich41v4294/fieldtick/blob/store-assets/en-US/phone/5.png?raw=true" alt="Google Play screenshot 5" width="150">
  <img src="https://github.com/mich41v4294/fieldtick/blob/store-assets/en-US/phone/6.png?raw=true" alt="Google Play screenshot 6" width="150">
</p>

<sub>Generated in CI from the app's real screens (`store-assets` workflow) and kept on the `store-assets` branch, not in the history of `main`. All images: [English](https://github.com/mich41v4294/fieldtick/tree/store-assets/en-US), [Čeština](https://github.com/mich41v4294/fieldtick/tree/store-assets/cs-CZ), [Slovenčina](https://github.com/mich41v4294/fieldtick/tree/store-assets/sk).</sub>
<!-- END GENERATED: store-gallery -->

## Features

- **Group mode, no server, no signal needed:** walk with friends and see each other on the map. Each phone shows the others' live positions, tracks, finds and high-alarm markers, a members strip on the Live screen, and one shared record of the outing in Records. Everything is end-to-end encrypted between your phones and goes directly between them: over Bluetooth and Wi-Fi (Google Play services *Nearby*, which needs no mobile signal) or over a shared Wi-Fi or a phone hotspot (works without Play services, for example on GrapheneOS). There is no server and no account; you invite friends with a QR code (or a typed code) and approve each one on your phone, and nothing is sent unless you start or join an outing. A group can have several organizers (any organizer can promote, demote or hand over the role, remove a member or rotate the keys); when approving a new member, an organizer chooses how much of the group's earlier outings that member may read (by default only from now on). Data a phone missed while out of range is caught up automatically when you meet again, and a friend's find can be kept in your own finds. Every find has a visibility: Private (only you), Group (your group, the default during an outing) or Shareable (may also be published); Private finds are never sent. Find photos travel as small thumbnails, and a friend can fetch the full photo on Wi-Fi or a hotspot. A member without a detector can share just their position. Leaderboards for each outing (during and after it) and for the whole group (with a date range) rank members on a fair comparison (the best find as a multiple of the finder's own background, never counts per second, which differ between detectors) plus most finds, hottest find, ground covered and longest walk; only shared finds count for others, results are saved on your phone and included in your backup, and a board can be shared as CSV or an image. Range is phone radio range, roughly 30 to 100 m in the open, not a long-range radio. See [PRIVACY.md](PRIVACY.md).
- **Connection** to a supported detector over Bluetooth LE, Classic Bluetooth SPP, USB OTG serial/bulk, LAN/Wi-Fi TCP or HTTP, or audio input. Transports use their appropriate reconnect and permission behavior. If data stops, a watchdog alarms after 5 s (warning) and 15 s (connection lost), so a silent link never looks like "all clear". A foreground service keeps it running with the screen off. After a Bluetooth drop, a RadiaCode replays what it recorded while the link was down and FieldTick fills the gap in the session (readings positioned from the phone's GPS track); you can switch the connection alert on the phone and on the watch separately. While a survey runs, going home keeps the dose rate and chart in a small picture-in-picture window. Drivers that are still experimental are labelled "Experimental" in every detector picker; the *Experimental detectors* switch (Settings › Diagnostics › Detectors, on by default) hides them.
- **Request support for your detector:** Settings › Detector (also Help and feedback, About, Diagnostics, and the Connect sheet when a scan finds nothing) opens one six-step flow. It first checks whether your detector is already supported (or experimental), then finds it with an unfiltered, read-only scan, listens to it for about 30 seconds (it sends no commands), lets you mark what you did on the detector, shows exactly what will be shared (with a per-group opt-out), and saves a redacted capture ZIP to Downloads before opening a prefilled GitHub request. Serial numbers and addresses are replaced by codes; location, photos and contacts are never included. Offline? *Save for later* keeps the file for 30 days and reminds you before it is deleted. Technical users can also open an issue on GitHub directly.
- **Live screen** in Material 3 Expressive style:
  - dose rate (µSv/h) or count rate (cps);
  - × background and σ above background;
  - trend and history chart;
  - sunlight mode and glove mode.
- **Prospecting tools:**
  - background capture;
  - significance-based hotspot detection;
  - **peak locator:** after a hotspot it estimates where the maximum was on your path (corrected for the detector's delay), says "peak about 6 m behind you", shows a dashed pin with its confidence circle on the map and offers *Navigate to*, *Mark as find* and a pinpoint mode (the reading as a share of the peak, with peak hold and a hotter/colder pitch); switch it on or off from the Live status row, or switch the whole feature off in Settings › Alarms; it also works on the watch;
  - rock measurement that counts until the result is statistically settled;
  - rock catalogue: photo grid with sort, filters and grouping, side-by-side compare of 2 to 4 rocks with significance, and a printable mineral sheet (PDF, A4 / Letter);
  - a leaderboard to compare finds fairly between detectors.
- **Audio:**
  - Geiger-style ticks and a hotter/colder pitch accent;
  - quick sound profiles from the sound icon on the Live screen (ticks, voice readings and alarm sounds: all, high alarms only, or none); mute silences everything, alarms included, with a warning card while it lasts;
  - spoken readings and alarms in English, Czech or Slovak;
  - an earbud tap announces the current reading.
- **Alarms:**
  - absolute dose-rate ladder;
  - relative-to-background and hotspot alarms;
  - session dose, battery and connection alarms;
  - mirrors the detector's own alarms when the driver provides them.
  - Hysteresis stops alarms flapping near thresholds. High alarm and CONNECTION LOST always come back after you acknowledge them.
- **Wear OS app:**
  - live value and gauge;
  - a distinct vibration pattern per alarm;
  - a guard that alarms when the phone goes silent;
  - watch actions: announce, mute, mark find, set background, find my detector;
  - install or update the watch app from the phone (sideload builds only; see [docs/RELEASING.md](docs/RELEASING.md)): an APK transfer over the Wear Data Layer when FieldTick is already on the watch, or ADB over Wi-Fi with the pairing code when it is not, both after a package and signing-key check;
  - five custom watch faces (Watch Face Format packages, `wear-watchface/`), bundled inside the watch app and installed from its **Watch faces** page with Wear OS 6 Watch Face Push, one face at a time (watches on Wear OS 5 and older have no FieldTick face). They are fed by the same complication providers that stock watch faces (including Samsung's) can be configured with, and nothing is hard-wired: every complication slot, the alarm ring included, can be replaced by any provider or cleared; every face has *Background*, *Theme* (including two **Night Mode** presets: low-blue, no seconds, pure-black background; alarm colours stay recognisable) and *Font* settings, and ambient mode is minimal and dim. Each face is described in the generated [Watch faces](#watch-faces) section below.
- **Map:**
  - GPS track and heat grid;
  - a survey history heat map built from every survey you have recorded (hottest or average reading per cell, cells matched to the zoom level from about 12 m up to 3 km; optional filters by date range, detector or chosen surveys; adjustable opacity), drawn in a colour-blind-safe ramp that follows your own alarm levels, with a legend in your dose-rate unit;
  - finds with photos, marked on the map in the same ramp with a different shape per alarm band (so colour is never the only cue); tap one for its dose rate, unit and date;
  - offline map regions;
  - an optional **Geology** overlay (Layers › Advanced › Geology & radiation, off by default; worldwide bedrock from [Macrostrat](https://macrostrat.org), online only): tap the map to see the rock unit there, its lithology, age and the source map. The tap sends the tapped coordinates to Macrostrat, listed in the [privacy policy](PRIVACY.md);
  - **one layers sheet** instead of separate layer buttons: the Layers button (top bar, with a count of what is on) opens **Map style**, five curated styles (Field, Prospecting, History, Terrain, Radiation) plus your own saved ones, a "Right now" summary of the background and overlays with a note for any that show nothing at the current zoom or place, and the way to **Advanced: all layers**. Advanced has one exclusive **Background** (Topo, Standard, Satellite, Tourist, Historic) and the overlays grouped by purpose: Terrain (relief shading, LiDAR with its own opacity slider and the source picked for your area, tilted 3D), Geology & radiation, Nature & land (protected areas, cadastral parcels, contour lines), Community sources, and My data (your track, finds, heat, coverage, sweep areas, the group during an outing, imported layers), plus offline maps and a "Map not loading? Report it" link. Satellite is one tile: the national orthophoto where there is one, Sentinel-2 elsewhere. Czech-only layers are hidden while the map is elsewhere and come back with the view. Quick switches under the top bar (Finds, Track, Survey heat and Coverage by default; pin up to four with the pin icon) show only layers that have something on the map, and a small Legend pill explains what is switched on. Your layer choices are kept across restarts;
  - your own GPX / OsmAnd layers (imported through the Import Hub, up to 200 MiB per file, stored as files and included in backups; layers of any size draw smoothly: big ones are indexed once, on first display, and only the visible part is drawn); tap a point for its details: every field of the file (OsmAnd HTML descriptions and GDAL/OGR attributes read as label and value), its photos in a small gallery (downloaded from the file's own website only when you open the point) and its links ([how to write such files](docs/IMPORT_FORMATS.md#point-details-names-fields-and-photos-osmand-style-gpx));
  - **Search the map** in one field: your finds (name, note or label ID), imported GPX waypoints, sweep areas and group members, an offline gazetteer of places, mountains and mines (GeoNames, works without signal), online place search (Photon/OpenStreetMap, can be switched off) and coordinates in any common format or Plus codes;
  - **Works with other map apps:** FieldTick opens `geo:` links and takes shared text or links, so [GeoShare](https://github.com/jakubvalenta/geoshare), Google Maps, Mapy.cz / Mapy.com, OpenStreetMap, OsmAnd and Organic Maps can hand it a place (long Google Maps, Mapy.cz and OpenStreetMap links, `geo:` links with a name and zoom, plain or degree coordinates and Plus codes are read on the phone; short links such as `maps.app.goo.gl` or `mapy.cz/s/…` are looked up only after you confirm, or via GeoShare). The place opens as a pin with *Navigate to*, *Save as find*, *Plan sweep around here* and *Copy coordinates*. Every place has *Share location* (find, map point, waypoint, search result, walk start and end, group member): *Open in Google Maps*, *Start navigation*, *Open in Mapy.cz*, *Open in any map app* (the `geo:` chooser), *Copy coordinates* (decimal or degrees) and *Share as text*; for a Private or Group find you choose exact or approximate first.
  - **Navigate to** any point: a find, a waypoint of an imported GPX layer, a spot you long-press on the map (or, in a group, a friend), with one bearing arrow, distance and GPS-accuracy card that works offline, optional spoken guidance (distance and "to the left / straight ahead") and a stop button;
  - **Coverage and sweep helper** for combing a mine dump or a field: a Coverage layer shades the ground your detector's footprint has swept (about 3 m on each side, narrower when you walk too fast), and the percentage of an area you have covered is shown for any area you draw on the map or pick from an imported GPX layer. Define an area four ways (draw it with big draggable corners, walk its boundary, drop a circle, or pick an imported polygon), keep a named list of saved areas (percent covered, last swept, rename, duplicate, edit later) and preview the plan before you start: line style, spacing, direction, number of lines, walking time. The sweep helper then lays parallel lines over that area (spacing and direction up to you, or along its long side), shows the next line and your progress, marks lines done from what you actually walked, and can speak "line 4 of 12" and "off the line, 6 metres". In a group the lines are split among everyone's phones without any setup, and everybody's coverage is shown together, so one outing covers the area once. Any member can propose a sweep (the others accept or say "not now"), and a tap on a line takes or releases it (needs group mode on every phone);
  - an elevation and dose profile on every track that has altitude (also imported `.rctrk` / bGeigie tracks): elevation as an area, dose rate as a line in the map's dose-band colours (averaged per point like the dose-rate chart, with a faint line for the peaks), finds as markers, with ascent, descent, lowest and highest point and the peak dose rate; distance or time on the x axis, pinch to zoom, and scrubbing the chart highlights the point on the map (tap the full-screen track to highlight it on the chart). Session detail also has a **timeline playback**: a scrubber under the dose-rate chart (with ticks for finds and alarms, previous/next event), play/pause at 1×, 10×, 60× or the whole walk in 30 s, and a readout of time, dose rate, count rate, speed, elevation and distance from the start; the marker follows on the map (full-screen map has its own transport bar and follows until you pan), the cursor survives rotation, and screen readers hear the readout once the cursor settles. Elevation is smoothed GPS altitude, or the phone barometer anchored to GPS when it has one; it is never downloaded from a terrain model;
  - read-only community layers on the same map: [Žhavá místa](https://www.zhavamista.cz) places, routes and stations, [Safecast](https://safecast.org) volunteer readings (bGeigie drives) and the German [BfS](https://odlinfo.bfs.de) ambient dose-rate probes (hourly values), with one near-me list, search and detail sheet across both.
- **Spectrum:**
  - live and saved spectra;
  - the spectrum recorded along the walk: a spectrogram of the session, the spectrum of any stretch (summed) with total energy, the track coloured by U, Th and K, and `.rcspg` spectrogram export and import;
  - isotope markers; tap a peak or a marker for offline facts (half-life, decay mode, strongest gamma lines, the decay chain, typical sources; nothing is downloaded);
  - an *indicative* K / U / Th hint.
- **Export and sharing:**
  - RadiaCode `.rctrk` track and spectrum XML, N42, CSV, GPX, KML, GeoJSON, and a Safecast-ready bGeigie `.LOG` that you upload yourself (no network request);
  - shareable "find cards";
  - coordinate blurring for public sharing;
  - *Trim start and end* in every share and export of a walk: drag two handles to leave out the part near where it started and ended (your home, car or cottage) and see the cut live on a map; Settings › Sharing sets where the handles start. Only the shared copy is trimmed.
- **Android Auto (IoT category):** the connected detector on the car screen: dose rate with the alarm level in words (and colour), link state, last alert, *Start/Stop survey* and *Mark spot to revisit*; warnings and worse can also appear as car notifications (rate-limited). It uses only Android Auto's own templates, so it stays within driver-distraction rules: connecting a detector, settings and exports stay on the phone. A build option (`-Pfieldtick.androidAuto`): on in sideload builds (which need "Unknown sources" in Android Auto's developer settings), off in Google Play builds for now. Not a navigation or driving aid; see [docs/design/CAR_MODE.md](docs/design/CAR_MODE.md).
- **Settings search and restore defaults:** a search field at the top of Settings finds a setting or page by name across all pages and opens it at that setting; each settings page has *Restore defaults* (with Undo) that resets only that page.
- **Home-screen widget and Quick Settings tiles:** a Material You widget (2×1, 2×2 and 3×2) shows the dose rate in your unit, the alarm level (colour, shape and word, never colour alone), the trend arrow, the connection state and the survey time, with *Start/Stop survey* and *Mark find* buttons. Two Quick Settings tiles do the same from the notification shade: *Survey* (a toggle that shows the current dose) and *Mark find* (greyed out unless a survey is running); Settings › Display › Quick access adds them in one tap on Android 13+. The survey service refreshes them every few seconds only while a survey runs, and a widget that has lost its data says "No data" with the time of the last reading instead of showing an old value as live. When Android does not allow a start from the home screen, the button opens the app instead.
- **Backup, no account setup:** one ZIP with sessions, finds, photos, voice notes, imported custom map layers, settings and the results of your group outings (leaderboards with display names and totals; friends' finds only as counts, never their positions, tracks, photos, group keys or identities).
  - *Share backup…* hands it to any app through the Android share sheet (cloud storage, e-mail, messenger).
  - *Save to…* writes it to a file you pick (local storage or a cloud provider's folder).
  - *Automatic backup* drops a new ZIP into a folder you pick, daily and/or after each session, and keeps the newest ones.
  - Cloud sync is the same manual route: share or save the ZIP to Google Drive or any cloud app, and restore it from there; there is no account or background upload.
  - A reminder appears when the last backup is getting old. *Restore from file…* opens any backup file you pick with the Android file picker, including files kept in a cloud storage app.
- **QR sample labels:** every find has a short label ID (like `FT-7K3P-Q9XM`) shown on its page. *Make label* lays out a QR label for a Brother 62 mm roll, 50 × 30 mm stock or an A4 sheet of 3 × 8 (with a start position, for sheets already part used) and prints it through Android printing, saves a PDF or shares PNG images; select several finds in the list (long press) for a batch. The QR code holds only the find's random ID, no location, name or readings, so a label can travel with the sample. *Scan label* (Finds top bar and the Live record menu) reads it with the camera, with a torch toggle and big buttons for gloves, and opens the find, or says plainly that it is not on this phone; the label ID can also be typed. `fieldtick://find/<id>` links open the same way. Scanning is on-device (zxing, no Google services), the camera is used for nothing else.
- **Brother label printers (Wi-Fi and Bluetooth):** add a printer in Settings › Printers (find it on Wi-Fi, type its address, or pick a paired Bluetooth printer) and *Print on Brother* sends sample labels straight to it, one cut label after another, with progress and a clear retry / skip / use-the-loaded-roll choice when something is wrong (cover open, wrong roll, out of paper). The printer is asked what roll or tape is loaded and the label is laid out for it: on a wide roll (62 mm and up) a small QR code on the left and the details to its right, on narrow tape the code and a few lines along the tape. Choose what the label shows: label ID, name, person, date and time, location (off by default, because labels travel with the samples), main radiation chain (indicative) and dose rate. Implemented clean-room from Brother's published raster command references (QL-810W, QL-820NWB, QL-1110NWB, QL-1115NWB; PT-E550W, PT-P750W, PT-P900W, PT-P950NW, PT-P910BT; PT-P710BT as community-reported) and **tested with simulated printers only** until it has run on real hardware; details and how to verify on a printer are in [docs/printing/BROTHER.md](docs/printing/BROTHER.md). Printing stays between your phone and your printer.
- **Quick capture on Live:** *Mark find* opens a small panel above the toolbar and leaves the dose rate and Record, Stop and Mark find in reach. Without leaving Live you can add a photo (camera or gallery), record a voice note, type a name and choose who can see the find (Private, Group or Shareable; Group is the default during an outing). Every change is saved at once, there is no Save button; *Done*, Back or marking another find closes or switches it, *Open details* goes to the full find page, and *Undo* deletes the find for ten seconds. The panel shows the live dose rate and level next to the dose captured with the find, scrolls inside itself at large font sizes, and is a side card on tablets and unfolded foldables. It stays open after a rotation. Finds marked from the Quick Settings tile, the watch, the earbuds or car mode stay one touch and open no panel.
- **Voice notes on finds:** record a spoken note on a find, right after you mark it or later on its page: tap to start and stop, or hold the button like a walkie-talkie (up to 2 minutes each, several per find). The app pauses its ticks and routine speech while you talk, plays notes back with a seek bar, and can optionally turn one into text with Android's on-device speech recognition, so nothing leaves the phone. Notes are stored privately, are part of backups, and go into a shared trip only if you tick "Include voice notes".
- **Share a trip with friends, no server:** *Share trip…* packs one or several walks with their finds (and optionally photos without GPS metadata, and spectra) into a single `.fieldtick` file you send with any app. Positions are exact by default for friends, or rounded to about 100 m for wider sharing, and the start and end of each walk can be trimmed off; the file never contains a detector serial or any account. A friend opens it in FieldTick, sees a preview and either merges it into their records (private, marked "From …", deduplicated by UUID) or only shows it as a layer on the map. See [docs/IMPORT_FORMATS.md](docs/IMPORT_FORMATS.md#shared-trips-fieldtick).
- **Dose log and comparisons:** the dose you have collected over a period you choose (Settings › Dose log), compared with the natural background and, in the Dose log and in every session, with everyday reference doses (a banana, a chest X-ray, a flight; approximate effective doses, all bundled, see [docs/design/DOSE_COMPARISONS.md](docs/design/DOSE_COMPARISONS.md)). Optional personal day, month and year levels send one notification each when reached; they are your own reference, not a limit.
- **Check-source log:** Settings › Detector › Check source tracks whether a detector still reads the same on a reference source of your choice (a thoriated welding rod, a uraninite sample, potassium salt). *Run check* is guided: a background, then the source in the same place, counted until the net rate reaches your target uncertainty (3 % by default) or a time cap, with the live uncertainty on screen. Each detector and source gets a history chart with ±2σ error bars and its reference (the mean of the first runs, optionally corrected for the source's half-life), and a run that is off the reference is flagged in plain, factual words ("Reading 14 % below this source's reference (beyond expected statistical spread)"), never as a verdict on the detector's health. An opt-in reminder (every 30 days by default) notifies you when a check is due, the log is exported as CSV and is part of backups. See [docs/measurement/CHECK_SOURCE.md](docs/measurement/CHECK_SOURCE.md).
- **Share / Open-With Import Hub:** share or open FieldTick backup ZIPs, RadiaCode tracks (`.rctrk` TSV/JSON), Safecast bGeigie logs (`.LOG`, checksum-validated), spectrum XML (RadiaCode/BecqMoni and ANSI N42.42), detector settings snapshots (`.fieldtick-settings.json`), app settings (`.fieldtick-app-settings.json`), detector configs (`fieldtick.detector-config`), and photos directly into FieldTick with safe content sniffing and previews. See [docs/IMPORT_FORMATS.md](docs/IMPORT_FORMATS.md).
- **Integrations (opt-in):** stable **v1** JSON contract for automation and dashboards.
  - Local Android Broadcast API for Tasker, MacroDroid, Automate, and Home Assistant Companion ([`docs/integrations/BROADCAST_API.md`](docs/integrations/BROADCAST_API.md)).
  - MQTT (3.1.1 / 5.0, TLS / custom CA / SHA-256 pinning, Keystore-encrypted credentials) with Home Assistant auto-discovery ([`docs/integrations/MQTT.md`](docs/integrations/MQTT.md)).
  - Full v1 JSON Schema and privacy guarantees ([`docs/integrations/SCHEMA.md`](docs/integrations/SCHEMA.md)). Serials and coordinates are excluded unless opted in; finds are off by default.

> **Detector scope:** FieldTick adds only field measurement detectors. GamaOko stationary monitors are not included as detector drivers; their public readings remain available through the read-only Žhavá místa community layer.

<!-- BEGIN GENERATED: supported-detectors -->
## Supported detectors

Generated from metadata beside the production drivers; do not edit this section manually. Run `./gradlew generateDocs` after changing a driver or its metadata. Simulator entries are identified separately and are not hardware validation. Status describes driver maturity; detectors still marked experimental are labelled as such in the app and can be switched off in Settings › Diagnostics › Detectors › Experimental detectors. Every entry has a documentation link or an explicit note explaining the missing link. Drivers sharing a transport and guide are grouped so the transport is shown once.

### [Atom (AtomFast / AtomSwift / AtomTag)](docs/drivers/ATOM.md)

- **Transport:** Bluetooth LE (BLE GATT)
- **Status:** Supported; read-only
- **Models:** AtomFast, AtomSwift, AtomTag
- **Implemented:** Live count rate and device dose rate; Accumulated dose, battery and temperature; Diagnostics and firmware information
- **Limitations:** Read-only: no spectrum, alarms, time sync or settings writes. The pulse count rate is indicative and hardware testing is still pending.
- **Attribution:** OpenRadiation (Apache-2.0), ble2mqtt and atomfast-esp32 (MIT). See [NOTICE](NOTICE).

### [USB serial (USB OTG)](docs/drivers/USB_TRANSPORTS.md)

#### Atom Spectra (shproto)

- **Status:** Experimental
- **Models:** Atom Spectra
- **Implemented:** Live count rate; Gamma spectra and spectrum reset; Optional temperature, diagnostics and firmware information
- **Limitations:** Experimental: FTDI FT232R is a shared USB bridge and is never auto-claimed; sensitivity is an uncalibrated placeholder and physical hardware validation is pending.
- **Attribution:** FieldTick Kotlin code (Apache-2.0); VibeEngineering-LLC/atomspectra-esp32 protocol facts (MIT). See [NOTICE](NOTICE).

#### GQ GMC

- **Status:** Supported; read-only
- **Models:** GQ GMC-280, GQ GMC-300, GQ GMC-320, GQ GMC-500, GQ GMC-500+, GQ GMC-600, GQ GMC-600+, GQ GMC-800
- **Implemented:** Live count rate and interval counts; Diagnostics and firmware information
- **Limitations:** Read-only: CH340 is a shared USB bridge and is never auto-claimed; dose rate is derived from the device tube profile and physical hardware validation is pending.
- **Attribution:** FieldTick Kotlin code (Apache-2.0), mik3y/usb-serial-for-android (MIT), and GQ Electronics LLC protocol facts. See [NOTICE](NOTICE).

#### Rad Pro

- **Status:** Supported; read-only
- **Models:** FNIRSI GC-01, FNIRSI GC-03, Bosean FS-600, Bosean FS-1000, Bosean FS-5000, Bosean FS2011, GQ GMC-800, UNI-T UT334A
- **Implemented:** Live count rate and interval counts; Diagnostics and firmware information
- **Limitations:** Read-only: generic USB bridges are never auto-claimed; dose rate is derived from the reported tube sensitivity and physical hardware validation is pending.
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
- **Models:** uRADMonitor A3, uRADMonitor KIT1, uRADMonitor D
- **Implemented:** Live count rate; Temperature, diagnostics and firmware information
- **Limitations:** Experimental and read-only: HTTP polling has a 20 second minimum period, dose rate is estimated from CPM, and physical hardware validation is pending.
- **Attribution:** FieldTick Kotlin code (Apache-2.0); uRADMonitor protocol facts. See [NOTICE](NOTICE).

### [KC761 (A / B / C / CN)](docs/drivers/KC761.md)

- **Transport:** Bluetooth LE (BLE GATT), LAN / Wi-Fi (TCP)
- **Status:** Experimental; read-only
- **Models:** KC761A, KC761B, KC761C, KC761CN
- **Implemented:** Live count rate and device dose rate; Battery, temperature, diagnostics and firmware information; On-demand gamma spectra when calibration is available
- **Limitations:** Experimental and read-only: BLE requires MTU 185 or greater; LAN requires network access; the advertised name, service UUID and hardware behavior need confirmation; no writes, resets, alarms or time sync.
- **Attribution:** GImDX/kc761-ha (MIT) and vendor manual facts. See [NOTICE](NOTICE).

### [MultiGeiger](docs/drivers/MULTIGEIGER.md)

- **Transport:** Bluetooth LE (BLE Heart Rate service)
- **Status:** Supported; read-only
- **Models:** MultiGeiger
- **Implemented:** Live CPM-derived count rate; Tube-specific estimated dose conversion; Diagnostics and firmware information
- **Limitations:** Read-only BLE Heart Rate service; no device dose rate, spectrum, alarms or writes. BLE must be enabled in the MultiGeiger firmware and hardware testing is pending.
- **Attribution:** ecocurious2/MultiGeiger (GPL-3.0, facts only). See [NOTICE](NOTICE).

### [Open Gamma Detector](docs/drivers/USB_TRANSPORTS.md)

- **Transport:** USB serial (USB CDC)
- **Status:** Experimental
- **Models:** Open Gamma Detector
- **Implemented:** Live count rate and interval counts; Gamma spectra and spectrum reset; Diagnostics and firmware information
- **Limitations:** Experimental: generic RP2040 CDC devices are never auto-claimed; sensitivity is an uncalibrated placeholder and physical hardware validation is pending.
- **Attribution:** FieldTick Kotlin code (Apache-2.0); OpenGammaProject/Open-Gamma-Detector protocol facts (GPL-3.0). See [NOTICE](NOTICE).

### [RadiaCode (RC-101/102/103/103G/110)](docs/drivers/RADIACODE.md)

- **Transport:** Bluetooth LE (BLE GATT), USB bulk (vendor interface)
- **Status:** Supported
- **Models:** RadiaCode RC-101, RadiaCode RC-102, RadiaCode RC-103, RadiaCode RC-103G, RadiaCode RC-110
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
- **Models:** Raysid
- **Implemented:** Live count rate and device dose rate; battery, charging and temperature; Compressed spectra, spectrum and dose resets, device alarms, sound and vibration; Diagnostics, firmware information and RSSI; optional experimental reads
- **Limitations:** BLE GATT only; accumulated dose and some raw/version reads are experimental (badged in the picker) and available while Settings › Diagnostics › Detectors › Experimental detectors is on (the default), and hardware verification items remain in RAYSID.md.
- **Attribution:** LuRaCs RaysidClient (BSD-3-Clause), nullt3r/raysid-client (Apache-2.0), and manufacturer, GPL and unlicensed protocol facts. See [NOTICE](NOTICE).

### [Safecast bGeigie](docs/drivers/BGEIGIE.md)

- **Transport:** Bluetooth LE (BLE GATT)
- **Status:** Supported; read-only
- **Models:** Safecast bGeigie Nano, Safecast bGeigie Mini, Safecast bGeigie NX
- **Implemented:** Live CPM-derived count rate and exact five-second counts; Device GPS position, diagnostics and firmware information
- **Limitations:** Read-only BLE; dose rate is derived and labelled estimated, void counts are skipped, current bGeigieCast firmware disables BLE, and hardware testing is pending.
- **Attribution:** OpenRadiation (Apache-2.0) and Safecast protocol facts (no licence file). See [NOTICE](NOTICE).

### [ScintiCore](docs/drivers/SCINTICORE.md)

- **Transport:** Bluetooth LE (BLE GATT, WIM), USB serial (DPU UART, without the WIM)
- **Status:** Supported
- **Models:** ScintiCore
- **Implemented:** Live count rate, device dose rate and exact one-second counts; Battery and temperature; 4096-channel spectra, chunked transfer and spectrum reset; Sound/vibration control (mode-dependent), settings backup, confirmed energy-calibration restore; BLE click stream when enabled on the WIM, graceful power-off (WIM), diagnostics and firmware information
- **Limitations:** Hardware validation pending: verified against the published protocol documents and the firmware source (OK1GAL/ScintiCore_V1, WIM and DPU), but not yet tried on a physical unit. Over BLE the WIM serves spectra from a cache refreshed one 128-channel block per second (up to ~32 s old, and not cleared by a reset until it refreshes), reports no SiPM bias, and boots with its click stream off (click events are offered only when it has been switched on). Firmware version/serial are not reported by either link and firmware updates are USB-only (not implemented in-app); the DPU's USB-C port serves an ASCII debug CLI, so the binary serial protocol needs a UART adapter; generic serial adapters are never auto-claimed; $SBR baud switching and $SED raw EEPROM writes are deliberately not exposed.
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
<!-- END GENERATED: supported-detectors -->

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
<!-- BEGIN GENERATED: build-requirements -->
- JDK 21 (Temurin in CI)
- Android SDK with platform `android-37.2` and build tools 37.0.0
- Gradle 9.9.4 (use the wrapper), Android Gradle Plugin 9.5.3, Kotlin 2.5.0
- compileSdk 37.2; phone minSdk 31, targetSdk 37; watch minSdk 30, targetSdk 36
<!-- END GENERATED: build-requirements -->

Steps:
1. Put your SDK path in `local.properties`, which is not committed:
   ```properties
   sdk.dir=/path/to/android/sdk
   ```
2. Build:
   ```sh
   ./gradlew build                 # everything: unit, Robolectric and screenshot tests, lint
   ./gradlew readmeScreenshots     # re-render the README screenshots (docs/screenshots/readme/)
   ./gradlew generateDocs          # regenerate every generated doc region (detectors, import caps, DB schema, versions, ...)
   ./gradlew checkDocs             # fail if one is stale
   ./gradlew :app:assembleDebug    # phone app
   ./gradlew :wear:assembleDebug   # watch app (same applicationId, same signing key as the phone)
   # Google Play flavour: no "install/update the watch app from the phone", no Android Auto (see docs/RELEASING.md)
   ./gradlew :app:assembleRelease :wear:assembleRelease -Pfieldtick.playBuild=true
   # Android Auto is on for sideload builds and off for Play builds; override with -Pfieldtick.androidAuto=true|false
   # release builds of the phone and watch apps are shrunk by R8 (names not obfuscated); see docs/RELEASING.md for testing the shrunk build
   ```

Parts of the documentation are generated from the code (the **Supported detectors** section from the
`*-driver-metadata.json` files beside the drivers, the build requirements, size limits, database schema,
module graph and permissions table). After changing the source of such a fact, run `./gradlew generateDocs`
and commit the result; CI runs `checkDocs`, so a stale region fails the build. See
[Contributing](CONTRIBUTING.md#generated-documentation) and
[Adding a detector](docs/drivers/ADDING_A_DETECTOR.md) for the metadata format.

The app includes **detector simulators**: during onboarding choose "Try with simulator", or enable them with Settings › Diagnostics › Developer options (the RadiaCode simulator is also offered from the onboarding). They work without hardware and are not hardware-validation claims.

## Project layout

| Module | Purpose |
|---|---|
| `core/lang`, `core/codec`, `core/json`, `core/geo`, `core/appinfo`, `core/net`, `core/prefs`, `core/android` | Small shared bases: Kotlin helpers, byte, hex, checksum, CSV and XML codecs, the JSON writer and reader, geo maths and projections, app identity and User-Agent, HTTP client and request pacing, the preferences store, Android helpers |
| `core/detector`, `core/detector-testkit`, `core/capture` | Vendor-neutral driver API, transports, capabilities, conformance tests and the raw-capture format |
| `core/detector-*`, `core/audiopulse`, `core/audiopulse-android`, `core/audiologic` | Registered detector drivers and the audio-input driver; see the generated list above |
| `core/protocol` | RadiaCode protocol, data decoding and simulator; an implementation detail of the RadiaCode driver |
| `core/signal`, `core/alarms` | Statistics (background, σ, hotspots, rock measurement, isotope hints, nuclide facts) and the alarm engine |
| `core/audio`, `core/data`, `core/location`, `core/export` | Audio and speech, database and settings, GNSS, file formats |
| `core/terrain`, `core/geosearch` | Elevation sources for the sweep planner, offline and online place search, map link parsing |
| `core/group`, `core/group-transport-*`, `core/spake2` | Group mode: end-to-end encrypted sync, Nearby and LAN transports, invite key agreement |
| `core/integration-*`, `core/drive*`, `core/adb`, `core/car`, `core/fuzz` | MQTT and broadcast integration schema, optional Google Drive backup, watch install over ADB, Android Auto, fuzz targets |
| `core/brother` | Brother QL/PT raster protocol, model and media tables, label layout in printer dots, print-job runner (pure Kotlin) |
| `core/qr` | QR codec (zxing-core), sample label IDs and `fieldtick://` links, label layout, PDF output and Brother label rendering, CameraX scanner |
| `core/model`, `core/designsystem`, `core/wearbridge` | Shared models, theme, and the phone↔watch protocol |
| `feature/community` | Community-data layer shared by every source: `CommunitySource` interface, polite HTTP, cache, map layer, filters, near me, detail sheet |
| `feature/zhava`, `feature/safecast`, `feature/bfs` | The Žhavá místa, Safecast and BfS ODL sources (one interface each, registered in `app/ui/map/CommunitySources.kt`) |
| `feature/*` | Live, map, sessions and finds, spectrum, settings, group, importer, detector information |
| `app`, `wear` | Phone app (engine, foreground service, navigation) and Wear OS app |
| `wear-watchface` | The five Watch Face Format watch faces (analog "Chrono", digital, classic, minimal, tactical): generated resource-only packages, no code |
| `tools/screenshot-kit`, `tools/readme-composer` | README and Play listing screenshot suite: test helpers, the image composer and the store listing templates |
| `tools/readme-detectors` | Generates and checks every generated documentation region (detectors, schema, permissions, settings, licences, module graph, watch faces) |
| `tools/lint-rules`, `tools/capture-to-driver` | Custom lint rules for the architecture conventions; turns a raw capture into driver test fixtures |

The full module graph is in [docs/MODULES.md](docs/MODULES.md). [PLAN.md](PLAN.md) has the full design notes and implementation status. [docs/RELEASING.md](docs/RELEASING.md) explains releases, signing, the screenshots and the Google Play listing assets (`./gradlew storeAssets`).

## Not affiliated

- FieldTick is an independent project. It is **not affiliated with or endorsed by Radiacode Ltd** (RadiaCode detectors), **IN-NEW** (Raysid detectors) or the authors of any other supported detector. Product names and trademarks are used only to identify compatible hardware.
- **FieldTick does not include, download or redistribute any vendor firmware.** It only *reads* firmware version information. Firmware updates are done with the manufacturers' official apps; FieldTick can hand the detector over to them. Updating firmware is at your own risk: an interrupted update can require manufacturer service, and changes may affect your warranty.
- It is **not affiliated with Žhavá místa** (Spolek Žhavá Místa z. s.) either. Their data is shown read-only with attribution and links to the original records. It is licensed by its authors (CC BY-NC) and is not redistributed in this repository.
- It is **not affiliated with or endorsed by Safecast** either. "Safecast" is a registered trademark of the Momoko Ito Foundation; FieldTick uses the name only to credit the data and never shows their logo.

## Community data sources

The community layers are off until you switch them on in **Map → Layers → Advanced: all layers → Community**, and only the sources that are switched on are credited in the map's attribution bar. Data is fetched read-only, without an account or API key. The app caches it, sends at most one request per second per server, and backs off on errors. Test fixtures are hand-made; no data from either service is stored in this repository.

| Source | Data | Licence and credit shown |
|---|---|---|
| [Žhavá místa](https://www.zhavamista.cz) | Places, routes, monitoring stations, spectra, photos | Content © its authors and the Žhavá místa community, CC BY-NC. Shown read-only with links to each original record. |
| [Safecast](https://safecast.org) ([api.safecast.org](https://api.safecast.org)) | Measurements in view (newest 1000 per area from the last 10 years), bGeigie drives on tap, drive search | [CC0](https://safecast.org/data/). Credited anyway: "Radiation data © Safecast contributors, CC0". |
| [BfS ODL](https://odlinfo.bfs.de) ([www.imis.bfs.de](https://www.imis.bfs.de)) | Latest hourly ambient dose rate of the German ODL probes in view (about 1,700 probes; no point or history requests) | [Datenlizenz Deutschland – Namensnennung – Version 2.0](https://www.govdata.de/dl-de/by-2-0). Credited as "© Bundesamt für Strahlenschutz (BfS), Datenlizenz Deutschland – Namensnennung – Version 2.0". |

Safecast counts per minute are converted to µSv/h only with the factors Safecast's own map export uses. That is 334 CPM per µSv/h for bGeigie drives, plus the listed legacy devices. Any other count rate is shown raw in cpm. The Safecast interpolated map tiles are **not** used: no policy for third-party apps could be found.

## Privacy

FieldTick collects no data: no accounts, analytics, ads or crash reporting. Everything stays on your device unless you export or share it. Reporting a problem on GitHub is optional and always started by you. See the [privacy policy](PRIVACY.md) ([česky](PRIVACY.cs.md), [slovensky](PRIVACY.sk.md)); it is also in the app under Settings › About.

## Licence

FieldTick is licensed under the [Apache License 2.0](LICENSE).

Licences and attributions for all detector implementations and other third-party code are in [NOTICE](NOTICE) and [third_party_licenses/](third_party_licenses/).

Map data and tiles are credited in the app:
- © OpenStreetMap contributors, OpenFreeMap / OpenMapTiles; place search: Photon/Nominatim (OpenStreetMap) and GeoNames (CC BY 4.0);
- ČÚZK and GKÚ orthophotos (CC BY 4.0);
- optional national terrain/LIDAR hillshade from ČÚZK, ÚGKK SR/Freemap, GUGiK, GeoBasis-DE/BKG, basemap.at
  and Lechner DEM25 (licences and coverage: `docs/LIDAR_SOURCES.md`);
- optional geology overlay: Macrostrat (CC BY 4.0) and the original map sources it names;
- optional ČÚZK/GKÚ and global EOX Sentinel-2 satellite imagery, AWS Terrain Tiles and OpenTopoMap
  (sources, licences and offline terms: `docs/MAP_LAYER_SOURCES.md`).
