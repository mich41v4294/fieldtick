# Android Auto

FieldTick has a templated Android Auto app (Android for Cars App Library, category IoT) under `app/src/auto/kotlin/app/fieldtick/carapp/`. It shows the dose rate and level of the connected detector, Start/Stop survey, Mark spot, the last alerts, and mirrors alarm notifications onto the car screen. Design and category decision: [design/CAR_MODE.md](design/CAR_MODE.md); release checklist: [RELEASING.md](RELEASING.md).

## Build flag

Android Auto is compiled only when `-Pfieldtick.androidAuto=true`. The default follows the build type: **on for sideload builds, off whenever `-Pfieldtick.playBuild=true`** (Google Play builds leave it out for now); pass the property explicitly to override either way:

```sh
./gradlew :app:assembleRelease                                                      # sideload: Android Auto on
./gradlew :app:assembleRelease -Pfieldtick.playBuild=true                           # Play: off
./gradlew :app:assembleRelease -Pfieldtick.playBuild=true -Pfieldtick.androidAuto=true   # Play with Android Auto
./gradlew :app:assembleRelease -Pfieldtick.androidAuto=false                        # sideload without it
```

| Without Android Auto | With Android Auto |
|---|---|
| No `FieldTickCarAppService`, no `CarNotificationReceiver`, no `automotive_app_desc` / `androidx.car.app.minCarApiLevel` meta-data, no `androidx.car.app.CarAppService` intent filter in the merged manifest | `src/auto/AndroidManifest.xml` is merged into the debug and release manifests |
| `androidx.car.app:app` is not a dependency; no car notifications code (`:app` compiles the inert `src/noauto` hooks: alarm notifications are posted with plain `NotificationManagerCompat`) | `:app` compiles `src/auto/kotlin` (`carapp/`) and the car strings (`src/auto/res`) |
| The car app unit tests (`src/testAuto`) are not compiled | `./gradlew :app:testDebugUnitTest --tests "app.fieldtick.carapp.*"` |

The phone's own **car mode** (`ui/car/CarModeActivity`, `:core:car`, the "drive" Quick Settings tile and the car suggestion) is not Android Auto and is in every build. CI checks that the Play configuration has no car entries in its merged manifest or dependencies and that Play with Android Auto and sideload without it compile.

## Testing without a car: the Desktop Head Unit (DHU)

You need a phone with Android Auto from Play and the Android SDK package "Android Auto Desktop Head Unit Emulator". The project's emulators are `google_apis` images without Android Auto, so use a real phone.

1. Phone: Android Auto settings > tap "Version" 10 times > menu (three dots) > Developer settings > "Start head unit server". Sideloaded release builds also need "Unknown sources" in the same developer settings. Debug builds accept the DHU as a host; release builds accept only Google's hosts.
2. Computer: connect the phone, run `adb forward tcp:5277 tcp:5277` (add `-s <serial>` with several devices), then start `$ANDROID_SDK_ROOT/extras/google/auto/desktop-head-unit` (`--usb` for a wired phone).
3. In the Android Auto developer settings turn on "Enable debug overlay" to see the template step counter (the limit is five steps per task; FieldTick uses two).
4. In the DHU launcher open "FieldTick". Use the simulator detector on the phone (Settings > Developer options) to get values.
5. DHU console commands: `day` / `night` (theme), `restrict all` / `restrict none` (driving restrictions), `screenshot <file>.png`, `tap <x> <y>`, `dpad <direction>`, `sleep <s>`.

What to check, in order (the full list is in [RELEASING.md](RELEASING.md), "Manual test: Desktop Head Unit"):

- Opens in under 10 s; with no detector the screen says "Not connected" and Start survey tells the driver to use the phone.
- With the simulator: the value and the level word update (never faster than every 3 s), in `day` and `night`, also under `restrict all`.
- Mark spot answers with a toast; there is no text input anywhere.
- Notification: lower the warning threshold on the phone. One pop-up appears on the car screen, a second warning within a minute only goes to the notification centre, a "notice" never shows, and tapping the pop-up opens the FieldTick car home screen, not the phone UI.
- Unit tests that need no head unit (only in builds with Android Auto, the sideload default): `./gradlew :app:testDebugUnitTest --tests "app.fieldtick.carapp.*"`.

## PendingIntent policy

Every `PendingIntent` in the app is `FLAG_IMMUTABLE` except where Android requires otherwise:

| Where | Flag | Why |
| --- | --- | --- |
| `carapp/CarNotifications.kt` (car content intent) | `FLAG_MUTABLE` | The car host adds the binder extra that `CarContext.startCarApp` (in `CarNotificationReceiver`) needs. The intent is explicit: action, our own receiver component and our own package; the receiver is not exported. |
| USB permission requests (`UsbDeviceMonitor`, `AndroidUsbCapturePort`, `TransportDiscovery`) | `FLAG_MUTABLE` | The system fills in `EXTRA_DEVICE` and `EXTRA_PERMISSION_GRANTED`; explicit package set. |
| Backup share chooser callback (`BackupShare`) | `FLAG_MUTABLE` | The system fills in the chosen component. |
| Everything else (service actions, content intents, car mode, tiles) | `FLAG_IMMUTABLE` | Nothing is filled in by the receiver of the PendingIntent. |

`CarNotificationsTest` checks that no other file in the car code uses `FLAG_MUTABLE` and that the car content intent is explicit.
