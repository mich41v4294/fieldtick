# Watch complications: Samsung and stock-face compatibility

FieldTick offers three complication data sources: **Dose rate**, **Cumulative dose** and **Status**.

| Type | Dose rate | Cumulative dose | Status |
|---|---|---|---|
| SHORT_TEXT | value (at most 3 significant digits, at most 5 characters) + unit title | same | alarm level / REC / battery / age ("offline" for connection lost) |
| RANGED_VALUE | log-scale gauge, text as above, level colour ramp | dose against the session-dose alarm (else next decade) | alarm level code 0..5 (used by the FieldTick faces) |
| LONG_TEXT | "0.124 µSv/h · Normal" + background ratio | session and detector dose | details line |
| MONOCHROMATIC_IMAGE, SMALL_IMAGE (icon) | radiation icon | dose icon | warning icon while an alarm is up |
| GOAL_PROGRESS | - | session dose against its alarm | - |

The FieldTick watch faces (`:wear-watchface`: analog (Chrono), digital, classic, minimal and tactical) only *default* their slots to these sources (Dose rate, Cumulative dose, Status); every slot, including the alarm band, the alarm badge and the Digital face's three rings, is changeable or clearable in the face editor, and a cleared slot draws nothing (the Classic and Minimal faces draw quiet arc text with no box and keep the tap target). Text slots accept all eight types (SHORT_TEXT, LONG_TEXT, RANGED_VALUE, GOAL_PROGRESS, WEIGHTED_ELEMENTS, MONOCHROMATIC_IMAGE, SMALL_IMAGE, PHOTO_IMAGE); the rim slots RANGED_VALUE and GOAL_PROGRESS. The faces use Watch Face Format v4 (Wear OS 6); the cumulative dose's GOAL_PROGRESS form therefore works on the faces too. If the FieldTick watch app is not installed the slots fall back to system providers (battery, steps, unread count).

The alarm colours (band, badge, status pill) come from the Status provider's RANGED_VALUE alarm level 0..5 and are drawn only when the slot's data has exactly that range: the alarm works out of the box and any other provider in the slot is shown neutrally. The radiation and lightning icons at the bottom of the screenshots are the system tray (FieldTick's ongoing-activity icon and the charging indicator), not part of a face.

Numbers use `Fmt.sig3`: 0.123, 1.23, 12.3, 123, 1.2k (decimal separator follows the locale). Titles are bare units
(at most 5 characters) to fit the ~7-character title limit of stock faces. Every type has preview data
(`getPreviewData`), a content description, a tap action that opens the app, and a timeline that turns a live value into
the stale variant by itself. Updates are pushed on new frames (rate limited); `UPDATE_PERIOD_SECONDS` is the 300 s
platform minimum.

The emulator has no Samsung faces, so this is verified by unit tests (`ComplicationFactoryTest`) and on Google stock
faces only. Checklist for a Galaxy Watch (One UI Watch):

1. Long-press a stock face, Edit, tap a complication slot: "Dose rate", "Cumulative dose" and "Status" are listed under FieldTick.
2. Add each to a small (icon / short text) slot and a ring (ranged) slot: value shows at most 3 digits, no clipped title.
3. Add Status to an icon-only slot: radiation icon, warning triangle during an alarm, tinted by the face.
4. Add Cumulative dose to a goal-progress / ring slot (if the face offers one).
5. Start a session: values update within a few seconds; stop the phone feed: values show "–" / age instead of old data.
6. Tap each complication: the FieldTick app opens.
7. Ambient mode: text stays readable, no stale colours.
8. Report anything clipped or missing with the face name and slot shape.
