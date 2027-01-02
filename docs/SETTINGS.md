# Settings reference

Every setting you can change in FieldTick, where to find it and what it is set to out of the box. The table is
generated from the code (see `CONTRIBUTING.md`, "Generated docs"); settings that are backed up with the app settings
(`App settings`) are restored from a backup, UI preferences are not. Nothing here is uploaded anywhere: FieldTick
collects no data. Raw captures (**Diagnostics**) are off by default and stay on the phone.

<!-- BEGIN GENERATED: settings -->
Generated from the settings registry (`core/model` `SettingsRegistry`) and the English string resources; do not edit by hand. The registry is checked against the real defaults and stored keys by unit tests.

| Where | Setting | Default | Stored as | Description |
|---|---|---|---|---|
| Settings › Alarms › Dose-rate alarm levels | Notice | 1 µSv/h | `alarm.doseRateNotice` (double) | - |
| Settings › Alarms › Dose-rate alarm levels | Warning | 10 µSv/h | `alarm.doseRateWarning` (double) | - |
| Settings › Alarms › Dose-rate alarm levels | High alarm | 100 µSv/h | `alarm.doseRateDanger` (double) | - |
| Settings › Alarms › Relative to background | Background-relative alerts | On | `alarm.relativeEnabled` (boolean) | - |
| Settings › Alarms › Relative to background | Interesting | 3 × background | `alarm.relativeInteresting` (double) | Worth a closer look |
| Settings › Alarms › Relative to background | Hot | 10 × background | `alarm.relativeHot` (double) | A real find, stop and measure |
| Settings › Alarms › Hotspot detector | Statistical hotspot alert | On | `alarm.hotspotEnabled` (boolean) | Chirps when counts in a 2 s window rise significantly above background, even at low levels |
| Settings › Alarms › Hotspot detector | Threshold | 4 σ | `alarm.hotspotSigma` (double) | - |
| Settings › Alarms › Session dose | Session dose alarm | On | `alarm.sessionDoseEnabled` (boolean) | Dose accumulated since the session started |
| Settings › Alarms › Session dose | Limit | 10 µSv | `alarm.sessionDoseMicroSv` (double) | - |
| Settings › Alarms › Connection watchdog | Warn after | 5000 ms | `alarm.noDataWarnMs` (long) | - |
| Settings › Alarms › Connection watchdog | Alarm after | 15000 ms | `alarm.noDataAlarmMs` (long) | - |
| Settings › Alarms › Connection watchdog | Alert on the phone when the detector disconnects | On | `alarm.connectionAlertsEnabled` (boolean) | Sound, vibration, voice and heads-up alert on the phone for a silent link. The Live screen and the survey notification still show it. You can also mute the alarm channel in system settings. |
| Settings › Alarms › Connection watchdog | Alert on the watch when the detector disconnects | On | `alarm.connectionAlertsOnWatch` (boolean) | Vibration and full-screen alarm on the watch. Switch it off to keep the alert on the phone only. |
| Settings › Alarms › Connection watchdog | Repeat the lost-link alert | 30000 ms | `alarm.connectionReAlertMs` (long) | While the link stays down and you have not acknowledged it |
| Settings › Alarms › Connection watchdog | Announce when the detector connects again | On | `alarm.announceReconnect` (boolean) | Plays or says \u201Cconnection restored\u201D once readings return |
| Settings › Alarms › Battery | Detector battery | 20 % (warning) | `alarm.detectorBatteryWarnPct` (int) | - |
| Settings › Alarms › Battery | Detector battery | 10 % (critical) | `alarm.detectorBatteryCriticalPct` (int) | - |
| Settings › Alarms › Battery | Phone battery | 20 % (warning) | `alarm.phoneBatteryWarnPct` (int) | - |
| Settings › Alarms › Battery | Phone battery | 10 % (critical) | `alarm.phoneBatteryCriticalPct` (int) | - |
| Settings › Alarms › Backup alarm on the detector | Write alarms to the detector | On | `alarm.writeDeviceAlarms` (boolean) | - |
| Settings › Alarms › Peak locator | Peak locator and precision finding | On | `alarm.peakLocatorAvailable` (boolean) | Show the peak locator on the Live screen. Off hides its button and turns the feature off. |
| Settings › Alarms › Peak locator | Estimate where the peak was | On | `alarm.peakLocatorEnabled` (boolean) | After a hotspot, estimates where the maximum was on your path (corrected for the detector’s delay) and offers a map pin, navigation and a pinpoint mode |
| Settings › Alarms › Peak locator | Say it in the earbuds | On | `alarm.peakLocatorSpeak` (boolean) | Announces “peak about 6 metres behind you” once per hotspot; silent while muted |
| Settings › Sound & speech › Sound in your earbuds | Sound in your earbuds | MIXED | `audio.soundMode` (enum) | - |
| Settings › Sound & speech › Quick profiles | Active profile | ticks_voice | `audio.soundProfile` (string) | What the sound icon on the Live screen shows |
| Settings › Sound & speech › Quick profiles | Profile edits | (empty) | `audio.soundProfiles` (string) | Which parts each profile switches on, names, order and hidden profiles |
| Settings › Sound & speech | Tick volume | 0.7 0–1 | `audio.volume` (float) | - |
| Settings › Sound & speech › Spoken announcements | Announce readings periodically | On | `audio.announceEnabled` (boolean) | - |
| Settings › Sound & speech › Spoken announcements | Every | 60 s | `audio.announceIntervalS` (int) | - |
| Settings › Sound & speech › Spoken announcements | Only when changed by | 20 % | `audio.announceMinChangePct` (int) | - |
| Settings › Sound & speech › Spoken announcements | What to say | DOSE_RATE, BACKGROUND_RATIO, TREND | `audio.announceItems` (string set) | Short and number-first, e.g. “0.25 microsieverts, 3 times background, rising”. |
| Settings › Sound & speech › Hands-free | Earbud tap announces | On | `audio.headsetButtonAnnounces` (boolean) | - |
| Settings › Sound & speech › Hands-free | Alarms on the phone speaker too | Off | `audio.alarmsOnPhoneSpeaker` (boolean) | - |
| Settings › Sound & speech › Voice | Language | none (system default) | `audio.ttsLanguageTag` (string) | - |
| Settings › Sound & speech › Voice | Speech rate | 1 × | `audio.speechRate` (float) | - |
| Settings › Sound & speech › Voice | Speech engine | none (system default) | `ttsEngine` (string) | - |
| Settings › Sound & speech › Hands-free | Watch speaker | OFF | `watch.speaker` (enum) | Sound on the watch itself, for when you don’t wear earbuds. While the phone plays in earbuds, the watch sounds alarms only. |
| Settings › Display › Main reading | Big number shows | DOSE_RATE | `display.hero` (enum) | The other value is shown smaller underneath |
| Settings › Display › Main reading | Dose-rate unit | MICRO_SV_H | `display.doseRateUnit` (enum) | - |
| Settings › Display › Outdoors | Sunlight mode | Off | `display.sunlightMode` (boolean) | High-contrast black on white for direct sun |
| Settings › Display › Outdoors | Glove mode | Off | `display.gloveMode` (boolean) | Bigger buttons and rows, easier with gloves or wet fingers |
| Settings › Display › Outdoors | Keep screen on | Off | `display.keepScreenOn` (boolean) | While the live screen is open. Uses more battery. |
| Settings › Display › Appearance | Appearance mode | AUTO | `display.appearance` (enum) | Auto follows the system theme. Sunlight mode always uses a light, high-contrast theme. |
| Settings › Display › Appearance | Wallpaper colours | On | `display.dynamicColor` (boolean) | Tint the app with your wallpaper colours |
| Settings › Display › Quick access | Picture-in-picture | On | `display.pictureInPicture` (boolean) | While a survey runs, going home keeps the dose rate and chart in a small floating window |
| Settings › Detector › Live reading | Value display | SMOOTHED | `display.valueDisplay` (enum) | Smoothed: steadier reading averaged over up to 10 s. As on the detector: the raw value the detector shows, updates every second and fluctuates more. Recordings and exports always keep the raw values. |
| Settings › Watch › On the watch | Haptic Geiger | Off | `watch.hapticGeiger` (boolean) | - |
| Settings › Watch › On the watch | Live updates | 1 Hz | `watch.relayHz` (int) | - |
| Settings › Map | Base map | TOPO | `map.style` (enum) | Works offline in downloaded regions |
| Settings › Map | Heat grid cell | 4 m | `map.heatCellMeters` (int) | Smaller cells show more detail but need slower, denser sweeps |
| Settings › Map | Record GPS track | On | `map.recordTrack` (boolean) | Draws your path coloured by dose rate while a session runs |
| Settings › Map | Spectrum along the walk | On | `map.spectraAlongWalk` (boolean) | Saves the detector's spectrum while a session records, for the spectrogram, the spectrum of a stretch and the track coloured by U, Th and K. Detectors without spectra are not affected |
| Settings › Map | Spectrum interval | 20 s | `map.spectraIntervalS` (int) | Shorter slices resolve the walk better but read the detector more often; the default keeps live readings and alarms steady |
| Settings › Sharing › Privacy | New finds are private | On | `sharing.privateByDefault` (boolean) | Finds and sessions are only shared when you explicitly share them |
| Settings › Sharing › Privacy | Share private finds via MQTT | Off | `sharing.sharePrivateFindsViaMqtt` (boolean) | Off by default. When MQTT finds are enabled, private find notes and locations follow the MQTT privacy settings |
| Settings › Sharing › Privacy | Blur shared location | 500 m | `sharing.blurMeters` (int) | Rounds coordinates in shared summaries, cards and exports. “Exact” asks for confirmation on every share; photo cards always round to at least 100 m. Your own records keep the exact position. |
| Settings › Sharing › Privacy | Hide the start and end of shared tracks | 0 m | `sharing.trimStartEndMeters` (int) | Where the “Trim start and end” step of every share and export starts: it leaves out the part of a walk within this distance of where it started and where it ended, so a shared track does not lead to your home, car or cottage. Your own records are never changed. |
| Settings › Sharing › Privacy | Also hide the first and last minutes | 0 min | `sharing.trimStartEndMinutes` (int) | Leaves out this much time at each end too; each end loses whichever part is longer. |
| Settings › Sharing › You | Observer name | (empty) | `sharing.observerName` (string) | Shown on shared find cards and exports |
| Settings › Dose log › Counting | Start date | (empty) | `doseLog.startDate` (string) | Count from this day on. By default every recorded session counts. |
| Settings › Dose log › Counting | Include imported sessions | Off | `doseLog.includeImported` (boolean) | Sessions from files and shared trips are somebody else’s recording, so they are left out by default. |
| Settings › Dose log › Natural background reference | Reference dose rate | 0.1 µSv/h | `doseLog.backgroundMicroSvH` (double) | Outdoor natural gamma background used for the comparison. The default is 0.1 μSv/h. |
| Settings › Dose log › Personal reference levels | Daily level | 0 µSv | `doseLog.dayLevelMicroSv` (double) | Optional. FieldTick sends one notification when your total for the day, month or year reaches the level you set. It is your own reference, not a limit or a safety threshold. |
| Settings › Dose log › Personal reference levels | Monthly level | 0 µSv | `doseLog.monthLevelMicroSv` (double) | Optional. FieldTick sends one notification when your total for the day, month or year reaches the level you set. It is your own reference, not a limit or a safety threshold. |
| Settings › Dose log › Personal reference levels | Yearly level | 0 µSv | `doseLog.yearLevelMicroSv` (double) | Optional. FieldTick sends one notification when your total for the day, month or year reaches the level you set. It is your own reference, not a limit or a safety threshold. |
| Settings › Diagnostics › Raw captures | Capture raw data | Off | `rawCapture` (boolean) | Saves the first data buffers of every connection to a file in FieldTick’s own storage folder (Android/data/app.fieldtick/files/captures), for protocol debugging. Files stay on this phone and are not uploaded; clear them with FieldTick’s storage in Android settings. |
| Settings › Diagnostics › Detectors | Experimental detectors | On | `experimentalDetectors` (boolean) | Offer detectors whose support is still experimental and enable their experimental features. They are labelled “Experimental” wherever you choose a detector. |
| Settings › Diagnostics › Crash reports | Offer a bug report after a crash | On | `crashPrompt` (boolean) | On the next launch after FieldTick closed unexpectedly, ask whether to share a bug report. |
| Settings › Diagnostics › Developer | Developer options | Off | `developerMode` (boolean) | Show tools for testing without a detector |
| Settings › Diagnostics › Developer | Simulated detector | Off | `simulatorEnabled` (boolean) | A fake detector with random counts and scripted hotspots. Readings are not real! |
| Settings › Diagnostics › Developer | Random hotspots | Off | `simulatorHotspots` (boolean) | The simulator makes a hot spot on its own about every 90 seconds. Off: a steady background; use “Simulate dose spike” for a spike on demand. |
| Settings › Detector › Check source › Counting | Target uncertainty | 3 | `checkSourceTargetPercent` (float) | Counting the source stops when the net rate’s relative uncertainty (1σ) reaches this value. |
| Settings › Detector › Check source › Counting | Time limit for the source | 10 | `checkSourceMaxMinutes` (int) | Counting stops after this many minutes even if the target is not reached. |
| Settings › Detector › Check source › Drift flags | Runs in the reference | 3 | `checkSourceReferenceRuns` (int) | The first runs on a detector set its reference; later runs are compared with it. |
| Settings › Detector › Check source › Drift flags | Percent limit | 10 | `checkSourceDriftPercent` (int) | Flag a run that differs from the reference by more than this. 0 turns it off. |
| Settings › Detector › Check source › Drift flags | Statistical limit | 3 | `checkSourceDriftSigma` (float) | Flag a run that differs from the reference by more than this many standard deviations (σ). |
| Settings › Detector › Check source › Reminder | Remind me to run a check | Off | `checkSourceReminder` (boolean) | A notification when the last check is older than the interval below. |
| Settings › Detector › Check source › Reminder | Remind after | 30 | `checkSourceReminderDays` (int) | Days since the last check. |
| Settings › Group › You | Your name in the group | (empty) | `group.displayName` (string) | Friends see this name. No device name or account is used. |
| Settings › Group › You | Your colour | -11094807 | `group.colour` (int) | - |
| Settings › Group › Sharing | Share my finds automatically | On | `group.autoShareFinds` (boolean) | During an outing, new finds are set to Group and sent to your group. Private finds are never sent. |
| Settings › Group › Sharing | Share my alarms | On | `group.shareAlarms` (boolean) | Friends see a marker where your detector raised an alarm. |
| Settings › Group › Notifications | Notify me of friends’ alarms | Off | `group.notifyMemberAlarms` (boolean) | A notification with sound and vibration when a friend on your outing reports a high alarm. You can change the sound in the system settings (Friends’ alarms). Off by default. |
| Settings › Group › Notifications | Show friends’ alarms on my watch | Off | `group.mirrorToWatch` (boolean) | Shown on the watch as a notice, never as your own alarm. Works with or without the phone notification above. |
| Settings › Group › Connection | Bluetooth and Wi-Fi (Nearby) | On | `group.transportNearby` (boolean) | Works without any network. Needs Google Play services. |
| Settings › Group › Sharing | Download friends’ photo thumbnails automatically | On | `group.fetchThumbnails` (boolean) | Small previews (up to 60 KB) arrive in the background when the link is idle. Full photos are only fetched when you ask. |
| Settings › Group › Sharing | Allow friends to share my finds and tracks publicly | Off | `group.allowPublicSharing` (boolean) | Without this, only you can send your data to public places such as Žhavá místa; friends can still share it with each other. Off by default. |
| Settings › Group › Connection | Shared Wi-Fi or hotspot | On | `group.transportLan` (boolean) | For phones without Google Play services, or in a hut or car. Works on a phone hotspot or a home Wi-Fi without client isolation. |
| Settings › Privacy › Online services | Online place search | On | `mapOnlineSearch` (boolean) | Sends the text you type in map search and the rough map centre to a public place-search service. |

Internal state (no screen): `watch.speakerChangedAtMs`, `onboardingDone`, `safetyAccepted`, `appStarts`, `feedbackTipDismissed`, `chartRange`, `chartLog`, `checkSourceReminderLast`, `labelFieldsMask`, `heatHistoryEnabled`, `heatHistoryStat`, `heatHistoryOpacity`, `heatHistoryRangeDays`, `heatHistoryDevice`, `heatHistorySessions`, `coverageEnabled`, `coverageScope`, `coverageFootprintM`, `sweepSpacingM`, `sweepAudioCues`, `navVoiceGuidance`, `mapShowTrack`, `mapShowHeat`, `mapShowFinds`, `mapShowCustom`, `mapShowLidar`, `mapShowTerrain`, `mapShowTourist`, `mapLidarOpacity`, `mapShowGeology`, `mapGeologyOpacity`, `mapShowProtectedAreas`, `mapShowCadastre`, `mapShowContours`, `mapQuickChips`, `mapPinnedLayers`, `mapSections`, `mapActiveStyle`, `mapUserStyles`, `mapLegendOpen`, `mapShowHistoric`, `mapHistoricEpoch`, `mapHistoricOpacity`, `mapHistoricRoads`, `map3dEnabled`, `map3dExaggeration`, `carBinDistanceM`, `carTooFastKmh`, `carVoiceCues`, `carSuggestEnter`, `carPassenger`, `carSuggestNever`, `carTheme`, `carSuggestDismissals`.
<!-- END GENERATED: settings -->
