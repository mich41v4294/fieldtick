# Permissions

Every Android permission the phone and watch apps declare, and why. The table is generated from the merged release
manifests in CI (so it includes permissions that libraries add) and from the hand-written reasons in
[`permissions.rationale.json`](permissions.rationale.json). A new permission without a reason fails the docs check.

<!-- BEGIN GENERATED: permissions -->
Generated from the merged release manifests (including library manifests) and `docs/permissions.rationale.json`; do not edit by hand. "Default" is the sideload build, "Play" the Google Play build (`-Pfieldtick.playBuild=true`).

| Permission | Phone default | Phone Play | Watch default | Watch Play | Why |
|---|---|---|---|---|---|
| `ACCESS_COARSE_LOCATION` | yes | yes | - | - | Approximate position for the optional GPS track and finds; asked at runtime, the survey works without it. |
| `ACCESS_FINE_LOCATION` | yes | yes | - | - | Precise position for the optional GPS track, finds and the map; asked at runtime, the survey works without it. |
| `ACCESS_LOCAL_NETWORK` | yes | yes | - | - | Android 17 local network protection: LAN and Wi-Fi detectors (TCP/HTTP), mDNS discovery and the optional local MQTT broker, printing sample labels on a Brother printer you set up (raw port 9100), and group mode with friends on the same Wi-Fi or a phone hotspot (asked together with Nearby devices). |
| `ACCESS_NETWORK_STATE` | yes | yes | - | - | Detect whether a network is up before connecting to a LAN detector, map tiles or an MQTT broker. |
| `ACCESS_WIFI_STATE` | yes | yes | - | - | Show which Wi-Fi network a LAN detector is reached on, and let group mode check the local network. |
| `BLUETOOTH_ADVERTISE` | yes | yes | - | - | Group mode: let friends' phones in the same group find yours over Bluetooth during an outing you started or joined (low-power advertisement, no names; asked only when you create or join a group). |
| `BLUETOOTH_CONNECT` | yes | yes | - | - | Connect to Bluetooth LE and Classic Bluetooth detectors, and to friends' phones in group mode, and to a paired Bluetooth label printer (Brother PT/QL) when you print a sample label. |
| `BLUETOOTH_SCAN` | yes | yes | - | - | Find nearby Bluetooth detectors and group-mode friends, and list the Bluetooth devices around you so you can pick your detector in Request support for a detector (declared neverForLocation, so no location permission is needed to scan). |
| `CAMERA` | yes | yes | - | - | The QR label scanner (reads a sample label with the live preview, analysed on the device and never stored or sent); also asked before taking a find photo with the camera app. Asked only when one of those is used. |
| `CHANGE_NETWORK_STATE` | yes | yes | - | - | Route traffic over the Wi-Fi a LAN detector is on, even when it has no internet. |
| `CHANGE_WIFI_MULTICAST_STATE` | yes | yes | - | - | Group mode on the local network: receive the multicast discovery beacon of friends' phones on the same Wi-Fi or hotspot. |
| `CHANGE_WIFI_STATE` | yes | yes | - | - | Group mode (Google Nearby): lets the system briefly use Wi-Fi for the direct link to friends' phones. |
| `FOREGROUND_SERVICE` | yes | yes | yes | yes | Keep the survey running with the screen off (foreground service). |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | yes | yes | - | - | Foreground service type for the detector connection. |
| `FOREGROUND_SERVICE_LOCATION` | yes | yes | - | - | Foreground service type for recording the GPS track while surveying, and for the opt-in "Share my position" in a group outing when no detector is running. |
| `FOREGROUND_SERVICE_MICROPHONE` | yes | yes | - | - | Foreground service type for the audio-input (sound card) detector. |
| `FOREGROUND_SERVICE_SPECIAL_USE` | - | - | yes | yes | Watch: keeps the live dose-rate relay and alarm service running. |
| `INTERNET` | yes | yes | - | - | Online map tiles, LAN/HTTP detectors, and the integrations and uploads the user turns on (MQTT, Safecast, community data). |
| `NEARBY_WIFI_DEVICES` | yes | yes | - | - | Group mode on Android 13+: connect directly to friends' phones over Wi-Fi during a group outing (declared neverForLocation, so no location permission is needed for it). |
| `POST_NOTIFICATIONS` | yes | yes | yes | yes | The survey notification and alarm notifications; asked at runtime, with a short explanation first, when a survey starts (never during onboarding). |
| `POST_PROMOTED_NOTIFICATIONS` | yes | yes | - | - | Show the live survey as a promoted (Live Updates) notification on Android 16+. |
| `RECEIVE_BOOT_COMPLETED` | yes | yes | - | - | Added by WorkManager so scheduled work (automatic backups) survives a reboot. |
| `RECORD_AUDIO` | yes | yes | - | - | The audio-input detector (acoustic Geiger pulses from a sound card) and voice notes on finds; asked only when one of them is used. |
| `REQUEST_COMPANION_RUN_IN_BACKGROUND` | yes | yes | - | - | Companion device pairing: let the detector connection keep running in the background. |
| `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND` | yes | yes | - | - | Companion device pairing: restart the survey service when the paired detector comes in range. |
| `REQUEST_INSTALL_PACKAGES` | - | - | yes | - | Watch, sideload build only: install a watch app update sent from the phone. Not in the Google Play build. |
| `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE` | yes | yes | - | - | Companion device pairing: be woken when the paired detector appears. |
| `USE_FULL_SCREEN_INTENT` | - | - | yes | yes | Watch: show the alarm screen over the lock screen when a dose-rate alarm fires. |
| `VIBRATE` | yes | yes | yes | yes | Haptic alarm and Geiger clicks. |
| `WAKE_LOCK` | yes | yes | yes | yes | Keep the CPU awake during a survey and while an alarm plays. |
| `app.fieldtick.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | yes | yes | yes | yes | Added by AndroidX: protects the app's own runtime-registered broadcast receivers from other apps. |
| `com.google.wear.permission.PUSH_WATCH_FACES` | - | - | yes | yes | Watch, Wear OS 6: install and update the FieldTick watch faces bundled in the watch app (Watch Face Push). Nothing is downloaded. |
| `com.google.wear.permission.SET_PUSHED_WATCH_FACE_AS_ACTIVE` | - | - | yes | yes | Watch, Wear OS 6: make the installed FieldTick watch face the active one when you tap Use on the Watch faces page; asked at runtime, the faces can also be picked in the watch face picker. |
<!-- END GENERATED: permissions -->
