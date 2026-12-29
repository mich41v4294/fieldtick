# Quick sound profiles

The sound icon in the top-right of the Live screen is a picker, like the announcement switch of a navigation app.

## What a profile is

A profile is an **overlay** on the Settings › Sound and speech values: it only says which parts may sound. It never
overwrites the tick style, volume, announcement interval/items or the speech language, so switching "Silent" and back
loses nothing. The mapping is one pure function, `SoundProfiles.effective(AudioConfig)` (core:model), applied in
`AudioOutputs.applyConfig`:

| Part | Off means |
| --- | --- |
| Ticks | tick style forced to Off (an enabled part never turns a setting on: tick style "Off" stays silent) |
| Voice readings | periodic announcements off (Announce button, earbud tap and the watch still speak: the user asked) |
| Alarm sounds | the app's alarm tone and spoken alarm: all / high alarms only / none |

Built-in profiles (ids are persisted, never rename): `silent` (high alarms only), `alerts` (all alarms), `ticks`
(ticks + alarms), `ticks_voice` (everything; the default, identical to how the app sounded before profiles existed).

## Alarm safety

- Every built-in profile keeps at least the high alarms and link loss. "Silent" is not deaf.
- "No alarm sounds" exists only as an explicit edit in Settings (with a warning in the editor), and while it is the
  active profile during a survey the Live screen shows a persistent card and the sound icon turns red.
- What it silences: only the app's own audio (alarm tone and spoken alarm). The alarm notification's sound and
  vibration (Settings › Notifications), the banner and the watch are separate channels and stay on.

## Mute

Mute is a temporary, unsaved switch that silences **everything** on the phone and the watch: ticks, routine and spoken
voice, alarm tones and spoken alarms (`AudioOutputs.setAllMuted`), the watch speaker, the watch's haptic Geiger and its
alarm buzz. Visual alarm indications (banner, notification text, watch screen) stay. Every entry point is the same
action: long-press the sound icon, the menu's first item, the survey notification, the PiP window and the watch. Because
alarms are silent while muted, the Live screen shows a persistent "Muted" card whose button unmutes in one tap.
Picking a profile ends a mute. The tick feedback guard (phone speaker next to the microphone) uses a separate tick-only
mute and does not count as the user's mute.

A Settings alarm preview and a voice sample always sound (explicit user action), muted or not.

## Watch

The profile and the mute reach the watch in `WatchSettingsMessage` (one appended byte: ticks, voice, alarm level; an older
phone's message without it allows everything, older watches ignore it). The watch applies it to its speaker (ticks,
readings, alarm earcon and speech), its haptic Geiger and its alarm buzz; the user's own watch speaker mode stays as set.

## Persistence

`audio.soundProfile` (active id) and `audio.soundProfiles` (edits: components, names, order, hidden; empty = defaults)
live in AppSettings, so backups, "Restore defaults" of the Sound page and docs/SETTINGS.md include them. There was no
persisted phone mute flag, so nothing needs migrating: an install without the keys gets `ticks_voice`.
