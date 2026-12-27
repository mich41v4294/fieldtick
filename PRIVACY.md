# FieldTick privacy policy

*Effective date: 2026-12-26. Other languages: [Čeština](PRIVACY.cs.md), [Slovenčina](PRIVACY.sk.md).*

**Short version: FieldTick collects no data about you. There are no accounts, no analytics, no advertising and no crash reporting, and the developer runs no server that receives anything from the app.**

This policy covers the FieldTick phone app and the FieldTick Wear OS watch app ("FieldTick", "the app").

## 1. What stays on your device

Everything you record or configure is stored only on your phone (live values and alarms are also shown on your paired watch):

- measurements, tracks, sessions, spectra, finds, notes, voice notes, rock samples and photos;
- your settings, saved detectors and their configuration;
- location fixes used to build tracks and place finds on the map, and, if your phone has a barometer, its air-pressure reading while you record (used only for the elevation profile).

The developer cannot see any of it. It leaves your device only when **you** export, share or back it up (for example "Share backup…", "Save to…", an export, or the Android share sheet), and then it goes to the app or place **you** choose. Once you hand a file to another app or service, that service's own privacy policy applies.

**Optional diagnostics.** If you turn on *Capture raw data* (Settings › Diagnostics, off by default) or create a bug-report ZIP, those files are also stored only on your device. They leave it only if you share them yourself.

**Crash records.** If FieldTick (or its watch app) crashes or stops responding, it stores a short crash record in its private storage on that device: time, app and Android version, device model, the stack trace and the last lines of the app's own connection log, with locations, detector serial numbers, notes and names removed. Nothing is sent anywhere; no crash-reporting service is used. When you build a bug report on the phone, it asks your own paired watch for the watch app's records over the Bluetooth link between the two (and Settings › Diagnostics lists and can delete them); they travel only between your watch and your phone. The records leave your devices only if you tap *Share* in the prompt shown on the next launch (or in Settings › Diagnostics) and choose where to send the bug report yourself. You can delete them there at any time or turn the prompt off.

**Reporting on GitHub (optional).** Settings › Help and feedback, About, the crash prompt and Settings › Diagnostics offer *Report on GitHub*. It is always started by you and the app sends nothing itself: it saves the bug-report ZIP to your Downloads folder and opens a GitHub issue form in your browser, pre-filled only with non-personal facts (app version and build type, Android version, phone make and model, and the detector model, firmware and connection type). You decide whether to submit the form or attach the ZIP. GitHub is a third party that requires an account; what you post there is public and GitHub's privacy statement applies.

**Requesting support for a detector (optional).** *Request support for a detector* (Settings › Help and feedback) lets you record how an unsupported detector talks, so a driver can be written for it. It starts only when you choose a device and agree on the first screen. The app lists the Bluetooth, USB and local-network devices around you (the Bluetooth scan permission is declared "never for location"), connects to the one you pick and only listens: it reads standard information (device name, model, firmware), switches on the detector's notifications, and records the raw bytes it receives for about half a minute, plus the actions you mark ("button pressed"). It sends no commands and no data to the detector. Bluetooth addresses, serial numbers, IP addresses, e-mail addresses and coordinates are replaced by codes or blanked bytes on your phone, and a review screen shows exactly what the ZIP contains, with each optional part (raw data, markers, notes) switchable. No location, photos, contacts or names are collected. Nothing leaves the phone until you press *Report on GitHub*: the app saves the ZIP to your Downloads folder and opens the issue form in your browser, and you attach the file yourself (or you choose *Share elsewhere* or *Save for later*; saved captures stay in the app's private storage for 30 days, then are deleted, with a reminder shortly before). GitHub's own policy applies to what you post.

## 2. What the app does not do

No advertising, no analytics or tracking SDKs, no crash-report upload, no user accounts or sign-in, no sale or sharing of personal data, no profiling. The app contains no code that sends data to the developer.

## 3. Network connections the app can make

These connections go directly from your device to the service named. They are not routed through the developer. Like any web request, each one reveals your device's IP address to that service and, for map and community data, the area you are looking at (tile or bounding-box coordinates). The app identifies itself only with a generic "FieldTick/<version>" user-agent; it sends no account, device or advertising identifier.

| When | Destination | What is sent |
|---|---|---|
| You view the map | Map tile and terrain servers: OpenFreeMap (tiles.openfreemap.org), AWS open-data terrain tiles (s3.amazonaws.com) and, for the optional imagery and LiDAR layers you switch on, OpenTopoMap, EOX, ČÚZK, GKÚ/ÚGKK SR, Freemap Slovakia (only while the GKÚ LiDAR service is unavailable), GUGiK, BKG, basemap.at, Lechner Knowledge Center, GURS, swisstopo, IGN (France and Spain), Digitaal Vlaanderen, SPW Wallonie, the UK Environment Agency, AHN (Esri Nederland) and the Autonomous Province of Bolzano – South Tyrol | Tile coordinates of the area shown |
| You press "Get elevation for this area" in the sweep planner | The national elevation services whose coverage contains the area, tried one after the other until one answers with data (ČÚZK, AHN/Esri Nederland, IGN France, GUGiK Poland, IGN Spain; near a border a neighbour's service may be asked first and returns nothing) and, where none does, the AWS open-data terrain tiles (s3.amazonaws.com) | The bounding box of the area you are planning (about 40 m wider than the area), that is, a location, as coordinates in the request. One request per area; the answer is stored on your device and the app does not ask again until you ask. Nothing about you or your finds is sent |
| You download an offline map region yourself | The same tile servers | Tile requests for the chosen region |
| You start an offline pack (Offline maps › Offline packs) | The map and terrain tile servers whose terms allow offline storage (the pack screen lists any provider that is left out and why), the elevation services of the sweep planner, and the community sources you have switched on (read-only) | The bounding box of the area you chose, as tile requests, an elevation request and a map-area request. Only on your tap; the app does not ask again until you press Update. Nothing about you or your finds is sent, and the pack list stays on your device |
| You open a community layer | Žhavá místa (mapa.zhavamista.cz) and Safecast (api.safecast.org), read-only | The map area (bounding box) you are viewing. The app only reads from these services; it does not upload your measurements to them |
| You type in the map search with *Online place search* on (Map tab › Search, on by default, one switch in the search panel) | Photon (photon.komoot.io, run by komoot, OpenStreetMap data); only after you press the search key and a first request failed, Nominatim (nominatim.openstreetmap.org, OpenStreetMap Foundation) | The text you typed (three or more characters, sent after you pause typing) and the centre of the map you are looking at, to rank nearby places first, plus the system language. No account, device or advertising identifier, and not your GPS position unless the map is centred there. Results are cached in memory only. Switch the option off and nothing you type leaves the device: the bundled place list (GeoNames, CC BY 4.0), your finds and your imported layers are searched offline |
| You open a map **short link** shared with FieldTick (maps.app.goo.gl, goo.gl/maps, mapy.cz/s/…, osm.org/go/…) and confirm *Look up* | Google, Seznam (Mapy.cz) or OpenStreetMap, whichever owns the link | One request to that link, only after you confirm it. The service sees your phone's internet address and which link it was; FieldTick sends no cookies, no account or device identifier, keeps no tracking parameters and does not store the link. Without confirming, nothing is sent: locations in `geo:` links, Plus codes, coordinates and the long Google Maps, Mapy.cz and OpenStreetMap links are read on the phone. GeoShare can look short links up for you instead |
| You choose *Share location* on a find, waypoint or any map point | The app you pick (Google Maps, Mapy.cz, a geo: map app such as OsmAnd or GeoShare, a messenger, the clipboard) | The coordinates (and the place name) you chose, as a link or text, handed to that app by Android; for a Private or Group find you first choose exact or approximate (blurred as in Settings), and nothing is sent by FieldTick itself |
| You switch on the MQTT / Home Assistant integration | The MQTT broker **you** configure | Readings, alarms, finds and, if your settings include it, position, using the credentials you typed (stored encrypted on the device) |
| You switch on the Android broadcast integration | Other apps on your own phone (Tasker, MacroDroid, the Home Assistant app, …) | Readings and alarms as local Android broadcasts that never leave the device |
| You connect a detector | The detector over Bluetooth LE, USB, audio input or your local network (LAN/Wi-Fi) | Commands to the detector; no internet involved |
| You use *Request support for a detector* | The unsupported detector you pick, over Bluetooth LE, Classic Bluetooth, USB or your local network | Nothing but standard reads and notification subscriptions (no commands, no data); the recording stays on your phone until you share it, no internet involved |
| You print a sample label on a Brother printer | The printer **you** set up in Settings › Printers, over your local network (raw port 9100) or Bluetooth | The label as a printer raster image and printer commands, directly from your phone to the printer; no internet involved. The label shows only the details you ticked; the location is off unless you turn it on |
| You use the Wear OS watch app | Your own paired watch, through the Google Play services Wearable Data Layer | Live values, alarms and settings, directly between your own devices |
| You create or join a group and start an outing | The phones of the friends in your group, directly over Bluetooth/Wi-Fi (Google Play services Nearby) or your local network | Your position, dose rate and the finds you set to Group or Shareable (finds set to Private are never sent), with a small thumbnail of their photos (at most 640 px, camera data removed); a full photo is sent only when a friend asks for it, and by default only over Wi-Fi or a hotspot. If you have no detector running you can choose to share just your position. All of it is end-to-end encrypted with keys only the group members hold. It never goes through the developer or any server; Google Play services' own Nearby processing is Google's and sees only encrypted data. Friends may send your finds and tracks to public places (for example Žhavá místa) only if you switched on "Allow friends to share my finds and tracks publicly" (off by default) |
| Sideload (non-Google-Play) builds only: you install the watch app from the phone | Your watch, over Wi-Fi debugging on your local network | The watch app package |

Optional direct Google Drive synchronisation is not part of the standard build. A build made with that option enabled sends the backup you ask for to your own Google Drive; Google handles the sign-in.

**Group results in your backup:** when an outing ends, FieldTick saves a summary of it on your phone (display names and colours of the members, the finds they chose to share, and totals such as distance and area covered), so you can look at past leaderboards. The backup file you create and share contains these summaries in a reduced form: the members' display names and colours, their totals (distance, duration, area covered) and how many finds each friend shared, plus your own finds in full. Friends' display names stay in the backup so the restored leaderboards still say who is who; the backup goes only where you send it. Friends' finds are only counted there: their names, positions and dose rates are not in the backup, and neither are friends' tracks, positions, photos, group keys or your group identity. A friend's find that you chose to *Keep* is your own copy and is backed up like your other finds. The backup goes wherever **you** send that file (for example your own Google Drive, through the Android share sheet or file picker). The leaderboard's *Export* shares a CSV or an image only with the app you choose, and never includes finds you kept private.

**Phone-to-phone transfer:** Android's cloud backup is off for FieldTick, and FieldTick tells Android's device-to-device transfer (when you set up a new phone) to copy nothing of the app either. Should a phone copy the app's database anyway, FieldTick deletes friends' group data from it the first time it starts, because the keys that belong to it never leave the old phone. To move your own data to a new phone, use the app's backup (*Settings › Backup*) and restore it there.

## 4. Permissions and why the app asks for them

Permissions are requested when the matching feature is used, and most are optional.

- **Nearby devices / Bluetooth (scan, connect):** find and talk to your detector. The scan permission is declared "never for location".
- **Location (precise and approximate):** record the track, mark where finds were made and show your position on the map. Kept on the device.
- **Microphone:** (1) for audio-input detectors that count pulses on the microphone or line input: the audio is analysed in memory for pulses and is never recorded or sent anywhere; (2) for **voice notes** on finds: the microphone is used only while you record one (a button you press, up to 2 minutes), and only while the app is on screen. The recording is saved as a file in the app's private storage and goes nowhere unless **you** include it in a backup or tick "Include voice notes" when sharing a trip. The optional *Transcribe* action uses Android's on-device speech recognizer only (never a network recognizer), so the audio does not leave your phone, and it is hidden where the phone has none. While a voice note is recorded or played, the app pauses its own ticks and routine speech (alarms still sound).
- **Nearby devices (group mode):** connect to the phones of friends in your group. It is asked only when you create or join a group. Nothing is searched for or advertised unless an outing is running; you can hide your position or leave at any time. If you share your position without a running survey, a foreground notification with a Stop button shows while GPS runs for the group. Friends keep what you already shared with them.
- **Notifications and foreground services (connected device, location, microphone):** the ongoing survey notification and alarm alerts, and keeping a survey running with the screen off.
- **Internet, network and Wi-Fi state, local network access:** the connections in section 3, LAN detectors and Wi-Fi label printers. On Android 17 and later, reaching a printer you typed in needs *local network* access (part of Nearby devices); looking for printers with the system picker does not.
- **Nearby devices / Bluetooth (printer):** listing your paired Bluetooth printers and printing on one. Nothing is searched for in the background; printers on Wi-Fi are looked for only while you have the *Find on Wi-Fi* sheet open.
- **Companion-device presence, vibration, wake lock, battery-optimisation exemption:** keep the detector link and alarms reliable in the background and alert you.
- **Camera and photos:** the camera permission is used for one thing, the **QR label scanner** (scanning the label on a rock sample opens its find). The live image is analysed in memory on your phone; no picture or video is ever recorded, stored or sent anywhere. It is asked for the first time you scan, and also before *Take photo* on a find, because Android requires it for apps that declare it (the photo itself is still taken by your camera app). Picking a photo uses the Android photo picker; only the picture you choose is copied into the app. A printed QR label contains only the find's random ID, never a location, a name, a reading or any personal data.
- **Watch app:** vibration, wake lock, notifications and a full-screen alert so that alarms reach you.

## 5. Children

FieldTick is not directed at children and does not knowingly collect data from anyone, including children.

## 6. Retention and deleting your data

Your data lives only on your device. Delete individual sessions, finds, spectra, photos and voice notes inside the app, or delete everything by clearing the app's storage in Android settings or uninstalling the app. Friends' data from a group (their tracks, finds, photos and the area they covered) stays on your phone after you leave the group or it ends, read-only under *Past groups*, until you choose *Delete friends' data* (you are asked when you leave). Files you exported or shared elsewhere must be deleted where you put them. Because the developer receives nothing, there is nothing to delete on a developer server.

## 7. Security

Data is stored in the app's private storage. MQTT passwords and similar secrets are encrypted with a key held in the Android Keystore. Map and community connections use HTTPS; MQTT uses TLS where you enable it. LAN detector links and plain MQTT are only as private as the network they use.

## 8. Changes

If this policy changes, the new version will be published with a new effective date in the project repository and shipped with the app. Material changes will also be noted in the release notes.

## 9. Contact

Questions or requests: please open an issue in the FieldTick GitHub repository (github.com/mich41v4294/fieldtick) or use the developer contact email shown on FieldTick's Google Play store listing.
