# Group mode: battery field test guide

What this measures: how much battery group mode costs on real phones, per transport and duty mode, so the defaults
(`GROUP_MODE.md` 3.6 and 14.3) can be tuned from numbers instead of estimates. The in-app counters tell you *what the
radio and the CPU did*; Android's battery statistics tell you *what it cost*. You need both.

## What you need
- Two to eight phones with the same FieldTick build (debug or release; release is what users get). Same Android
  version where possible. GrapheneOS phones without Play services can only run the LAN rows.
- A computer with `adb` and (optional) Battery Historian (https://github.com/google/battery-historian, a Docker image).
- Phones charged to at least 90 %, screen brightness fixed, Wi-Fi and Bluetooth on, mobile data and sync as in daily
  use, Adaptive Battery and battery saver off, no charger and no other heavy app. Same room temperature.
- Developer mode in FieldTick (Settings > About, tap the version), then Settings > Diagnostics > Developer.

## In-app counters (Diagnostics > Developer > Group power stats)
Per transport (Nearby, LAN): bytes and frames sent and received, links opened, time with a link up, wakeups (each
`start()` and each duty transition wakes the radio), time per duty mode. Totals: events in and out, events per second
(60 s average), signatures, verifications, AEAD operations, blob bytes. They count from process start; **Reset** zeroes
them. **Copy** puts the whole panel on the clipboard as text; paste it into your notes at the end of every run.

## Measuring with batterystats
Per phone, per run (replace `<serial>`; use the real serial only on your own test phones):

```sh
adb -s <serial> shell dumpsys batterystats --enable full-wake-history
adb -s <serial> shell dumpsys batterystats --reset
# ... run the scenario for the full duration, screen state as in the matrix ...
adb -s <serial> shell dumpsys batterystats --checkin > run-<name>-<serial>.checkin
adb -s <serial> bugreport run-<name>-<serial>.zip        # for Battery Historian
adb -s <serial> shell dumpsys batterystats app.fieldtick | head -120    # per-app summary
adb -s <serial> shell dumpsys batterystats --disable full-wake-history
```
Read from the per-app summary: *Estimated power use (mAh)* for `app.fieldtick`, CPU user/system time, wakelocks and
*Wifi / Bluetooth / GPS* entries, "Wakeup reasons" and "Foreground service" time. For the whole-device picture use the
battery level at start and end (`adb shell dumpsys battery | grep level`) and compare against the **baseline** run.
In Battery Historian load the bugreport zip and look at the lanes *Wifi radio*, *Bluetooth*, *Wakelock*,
*Foreground process* and *Mobile radio*; flat lanes mean the duty cycle works.

`dumpsys batterystats` attributes Nearby's Bluetooth/Wi-Fi Direct work to Google Play services, not FieldTick. For the
Nearby rows also read `adb shell dumpsys batterystats com.google.android.gms` and add its mAh to FieldTick's. On
phones without Play services the LAN rows are all attributed to FieldTick.

## Test matrix
Each row: 1 hour, screen **off** unless stated, phones within 5 m (Nearby) or on the same Wi-Fi / hotspot (LAN),
survey running on a simulator detector (Settings > Developer options) so the CPU and GPS load is the same everywhere,
GPS fixed with the phones lying still (stationary) for the first pass and walking for the second.

| # | Scenario | Members | Transport / mode | Notes |
|---|---|---|---|---|
| 0 | Baseline: survey only, no group | 1 | none | reference for every other row |
| 1 | Group joined, **no outing** | 2 | Nearby, idle | should cost about the baseline; counters stay near zero |
| 2 | Outing, Nearby FULL | 2 | Nearby FULL | force FULL by keeping the phones moving |
| 3 | Outing, Nearby BURST | 2 | Nearby BURST | phones near each other, mostly still |
| 4 | Outing, Nearby DUTY | 2 | Nearby DUTY | one phone out of range for 10 min blocks |
| 5 | Outing, ALONE | 2 | Nearby ALONE | the other phone switched off: the cost of "nobody there" |
| 6 | Outing, LAN | 2 | LAN keepalive | same Wi-Fi, then hotspot |
| 7 | Outing, 4 members | 4 | best available | relay traffic grows with members |
| 8 | Outing, 8 members | 8 | best available | the maximum group size |
| 9 | Screen **on**, Live screen | 2 | Nearby + LAN | adds rendering; compare with row 2 |
| 10 | Observer only ("Share my position", no detector) | 2 | Nearby | GPS foreground service without a survey |
| 11 | Photos | 2 | LAN | one find with a photo every 5 min; counts thumbnail and full-photo bytes |

Run rows 1, 2, 3, 6 and 7 first; add the others when the first results look off. Repeat each row twice and keep the
mean; discard a run when a phone reconnected to a different network, got a call or showed a thermal warning.

## What to record per run
Date, build (commit), phone model and Android version, row number, duration, battery % start and end, mAh from
batterystats (FieldTick and, for Nearby, Play services), the pasted *Group power stats* text from every phone, and
anything odd (a link that kept dropping, a transport that reported *Unavailable*).

## How to read the result
- Cost of group mode = row N minus row 0, in %/hour of battery. A good target is under 3 %/h for 2 to 4 members with
  the screen off. A row above 6 %/h needs a fix.
- If **wakeups** per hour are high (hundreds) while events per second is low, the duty cycle is waking the radio for
  nothing: lengthen the DUTY interval or the BURST window.
- If **link up** time is close to the whole run in ALONE (row 5), the transport is holding a link or discovery open
  with nobody there: ALONE must go to the slowest advertise/scan duty.
- If **signs + verifies** per hour are large (tens of thousands) the cause is presence or fix rate, not crypto cost
  (14.8 measured 0.17 ms per signature); lower the presence rate before touching crypto.
- Compare **bytes** with batterystats: a large byte count with a small mAh means the radio is efficient; a small byte
  count with a large mAh means the radio was kept awake (check wakeups and link-up time).
- Put the table of results into this file (or `docs/design/GROUP_MODE.md` 14) with the commit, then change the defaults
  in `GroupConfig` / `LinkManager` and repeat the affected rows.
