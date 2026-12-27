# Check-source log: method

A **check source** is a stable object you measure now and then, always the same way, to see whether a detector still reads
the same: a thoriated welding rod, a uraninite sample, potassium salt. The log shows a **change in the detector's reading of
that source**. It does not say why the reading changed (the detector, the placement, the temperature or the source itself)
and it makes no statement about the health or calibration of the detector.

Where: **Settings › Detector › Check source**. Code: `core/signal/.../CheckSource.kt` (all statistics, pure functions),
`core/data/.../CheckSourceRepository.kt` (tables `check_sources` and `check_runs`, schema v11), `app/.../ui/checksource/` (screens,
view models, CSV, reminder).

## A run

1. **Geometry.** Put the source at the same spot every time, for example on the detector's marked side. FieldTick cannot check
   this; the placement is usually the largest uncertainty of the whole method, larger than counting statistics.
2. **Background.** The source is kept away and the background is counted until its relative 1σ uncertainty reaches the target
   (after at least 60 s) or 3 min have passed. A background counted on the same detector within the last 2 hours can be reused.
3. **Source.** After you tap *Source in place*, the readings are discarded for a warm-up (the detector's own filter length,
   clamped to 2–20 s) so that background counts left in the filter do not bias the net rate low, then counted.

The detector reports a filtered rate with its own error. As in the rock measurement
([ROCK_MEASUREMENT_PROTOCOL.md](ROCK_MEASUREMENT_PROTOCOL.md)), the rate of a phase is the mean of its readings, its counting
time is the *combined time* of the filter length *m* and the credited span *s*, `M² / (M − m/3)` with `M = max(m, s)`, and its
uncertainty is `σ = √(rate / time)`. A gap in the data is credited at most 2 s per reading.

Net rate and uncertainty:

```
net = G − B          σ_net = √(σ_G² + σ_B²)
```

For example `G = 100 ± 2`, `B = 10 ± 1` give `90 ± 2.24` cps (2.5 %). The net dose rate is `Ḋ_G − Ḋ_B` with the σ scaled by the
source's dose per count; it is only stored when the detector measures a dose rate itself (not when it is derived from cps).

### When counting stops

Counting stops at the first of:

* **Target reached**: `σ_net / net ≤ target` (default 3 %, Settings › Check source) after at least 20 s of counting. The rule uses the
  uncertainty of the **net** rate, not the gross rate the rock measurement uses.
* **Limited by the background**: the background's own uncertainty alone puts the target out of reach (`σ_B / net > target`), and the
  source term is already at most half of it (`σ_G ≤ σ_B / 2`), so counting the source longer would improve `σ_net` by less than
  12 %. A longer background count is what helps. The result says so.
* **Time cap** (default 10 min) or **Stop now**. The result states that the target was not reached.

## The history and the reference

Runs are kept per **detector × source** (simulator runs are never mixed with real ones). The **reference** is built from the first
*N* runs on that detector (default 3): their net rates, each corrected for decay to the time of the first run, averaged with weights
`1/σ²`, with `σ_ref = 1 / √Σ(1/σᵢ²)`. Runs after that are compared with the reference.

**Decay.** Most check sources are effectively constant (U-238 4.5·10⁹ y, Th-232 1.4·10¹⁰ y, K-40 1.25·10⁹ y). Cs-137 loses
`1 − 2^(−1/30.08) = 2.3 %` per year. If you enter a half-life *T* for a source, a run `Δt` after the first run is compared with
`reference · 2^(−Δt/T)` instead of `reference`, and the chart's reference line follows the decay.

**Flags.** A run is compared with the expected value `e` (decayed reference): `d = net − e`, `z = d / √(σ_run² + σ_e²)`, and
`p = d / e` in percent. It is flagged **above** or **below** when `|z| > k` (default 3 σ) **or** `|p| >` the percent limit
(default 10 %; 0 turns this test off). Both tests exist because each fails alone: at thousands of counts a 1 % change is many σ,
while at a few counts a 20 % swing is only noise. The wording records which test fired:

* `Reading 14 % below this source's reference (beyond expected statistical spread)`: the σ test fired.
* `Reading 12 % below this source's reference`: only the percent limit fired; the run is also consistent with chance.
* `Consistent with this source's reference (-1.2 %)`: neither fired.

The first *N* runs are shown as "part of the reference" and are not judged. A reference whose net rate is not positive cannot be
used for a comparison.

## Reminder, export, backup

* **Reminder** (off by default): once a day a background job checks whether the newest run is older than the chosen number of days
  (default 30), or whether there is a source and no run at all, and then posts one low-priority notification. It posts at most one per
  interval. Nothing is sent anywhere.
* **CSV export** (per source or all): written to a file you pick. One row per run with UTC time, rates with σ, background, stop
  reason, temperature and battery when the detector reports them, and the expected rate, deviation and status. The detector is
  identified by its model and a short pseudonym (`D` and six hex digits of a hash), never a serial number.
* **Backup**: the log is part of the database, so backups, restores and the "newer data than the backup" safety check include it.
