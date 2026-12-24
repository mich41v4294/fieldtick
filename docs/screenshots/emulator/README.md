# Emulator screenshots (QA pass, 2026-12-23)

These were taken on emulators with the built-in **RadiaCode detector simulator**, not real hardware. The app also includes other driver simulators for development and testing:
- **Phone:** `ft_phone`, Android 36.1, 1344×2992 (the Example Phone resolution). Screenshots are downscaled to 900 px high.
- **Watch:** `ft_watch`, Wear OS 6.1, 454×454 round.

The simulator's walk scenario raises a hotspot roughly every 75 s. That is why many shots show alarms, and some show a heads-up notification at the top. The map streams online tiles; no offline regions were downloaded.

## Phone

| File | Shows |
|---|---|
| `phone-01-onboarding-welcome.png` | First-run welcome |
| `phone-02-onboarding-safety.png` | One-time safety note |
| `phone-03-onboarding-checklist.png` | Setup checklist after granting Bluetooth, notification, location and battery permissions through the real system dialogs |
| `phone-04-live-simulator.png` | Live screen right after "Try with simulator": hero reading, tiles, 5-min chart, floating toolbar |
| `phone-05-live-hotspot-banner.png` | Live screen scrolled down: the 5-min chart with three simulator hotspots crossing the ×10 and 1 µSv/h lines, and the Recording card with Stop. The file name is historical: the alarm banner and spiky hotspot hero are in `phone-24-czech-live.png`
| `phone-06-live-background-capture.png` | "Set background" 60 s capture with countdown and running mean |
| `phone-07-rock-measurement-result.png` | Rock measurement sheet result: ×bg, net cps, contact µSv/h, rank |
| `phone-08-finds-list.png` | Finds leaderboard with sort chips; one rock find with a photo |
| `phone-09-find-detail-photo.png` | Find detail after taking a photo with the emulator camera. The truncated "Take"/"From" buttons are a known issue |
| `phone-10-find-share-card.png` | Share photo card sheet (4:5 / 1:1 / 9:16, show-place toggle) |
| `phone-11-zhava-mista-sheet.png` | Share to Žhavá místa: publishing rules, coordinate blur, confirmation checkbox |
| `phone-12-map.png` | Map tab (online OpenFreeMap tiles) with position and controls |
| `phone-13-spectrum-live.png` | Live spectrum: log scale, U/Th/K line markers, detected peaks |
| `phone-14-spectrum-isotope-hint.png` | Isotope hint card: U/Th/K fractions, confidence, advice |
| `phone-15-saved-spectra.png` | Saved spectra list (the rock measurement plus a saved snapshot) |
| `phone-16-session-detail.png` | Session detail: max, duration, dose, background, dose-rate chart |
| `phone-17-session-export-sheet.png` | Session export: `.rctrk`, CSV, GPX, KML, GeoJSON (save or share) |
| `phone-18-settings.png` | Settings root |
| `phone-19-settings-alarms.png` | Alarm settings: safety ladder, background-relative alerts |
| `phone-20-diagnostics.png` | Diagnostics: debug bundle, record counters, raw captures |
| `phone-21-connect-sheet.png` | Connect sheet: scanning, with the Simulator entry |
| `phone-22-dark-live.png` | Live screen in dark mode |
| `phone-23-dark-spectrum.png` | Spectrum in dark mode |
| `phone-24-czech-live.png` | Live screen in Czech (decimal comma, translated alarm banner) |
| `phone-25-sunlight-glove-mode.png` | Sunlight and glove modes on |
| `phone-26-landscape-live.png` | Landscape: navigation rail, hero and chart, vertical toolbar |
| `phone-27-landscape-spectrum.png` | Landscape spectrum, two-pane |

## Watch

Without a paired phone, frames come from the **debug-only** `DemoFeedReceiver` (`wear/src/debug`, not in release builds). Example:

```
adb -s emulator-5556 shell am broadcast -n app.fieldtick/app.fieldtick.wear.debug.DemoFeedReceiver \
    -a app.fieldtick.wear.debug.DEMO --es cmd start
```

Other commands, passed as `--es cmd …`:
- `frame` with `--ef dose/cps/ratio/sigma` and `--ei alarm`: holds one frame at 1 Hz
- `alarm` with `--ei level` and `--es text`
- `silent`: the phone goes quiet
- `stop`: the session ends

| File | Shows |
|---|---|
| `watch-01-waiting-for-phone.png` | No session yet |
| `watch-02-live.png` | LIVE page: dose rate, gauge, ×bg/σ chips, cps ±%, 60 s sparkline, REC |
| `watch-03-live-hotspot.png` | LIVE during a hotspot (×12, orange level) |
| `watch-04-actions.png` | ACTIONS page: stop guard, mute, mark find… |
| `watch-05-status.png` | STATUS page: phone link, detector, session dose |
| `watch-06-live-lagging.png` | Frames late: value dimmed, amber phone icon |
| `watch-07-alarm-warning.png` | Full-screen WARNING alarm, after the text and button fixes |
| `watch-08-alarm-danger.png` | Full-screen DANGER alarm |
| `watch-09-alarm-connection-lost.png` | Watch-side "Connection lost" alarm when the phone goes silent |
