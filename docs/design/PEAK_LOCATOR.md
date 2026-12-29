# Peak locator and pinpoint mode

The hotspot (significance) alarm fires after the user has already walked past the source: the detector integrates (the
RadiaCode reports a device-filtered rate) and a walker covers 1 to 1.5 m every second. This feature turns the alarm into a
**position**: where on my path was the maximum, and how do I get back to it.

Everything is an **estimate** and is always called one. Nothing leaves the phone and nothing is stored beyond the finds
the user marks.

## Method (`:core:signal`, package `signal.peak`)

Input: the last 30 s before the hotspot episode up to its end (or, on demand, the last 90 s) of readings
`(wallMs, cps, sigma)` and GPS fixes `(wallMs, lat, lon, accuracy)`, plus the background in force.

1. **Track smoothing.** Walking steps are smaller than GPS noise, so the raw path is a zig-zag. The position of any moment
   is a locally weighted line fit of the fixes around it (tricube window of 7 s, weights 1/accuracy²). Fixes worse than 15 m
   are dropped, positions are not interpolated across a gap of more than 8 s.
2. **Detector lag.** A reading is modelled as the mean of the true rate over the `2 x lag` seconds before it (default lag
   2 s, the same `detectorLagS` as car mode), sampled at four points. Its model therefore uses the positions of that interval,
   not of its time stamp: this is the "shift readings back along the track".
3. **Source model.** `background + A / (standoff² + r²)` for a source at distance r (standoff 0.7 m keeps it finite when the
   path crosses the source). For every candidate position on a grid (0.5 to 2 m step, 12 m margin around the walk) the
   amplitude A is solved in closed form and the weighted misfit computed. Weights come from the reading sigma plus a 15 %
   model error of the excess. A misfit that is worse than the noise says it should be is rescaled, so unmodelled structure
   widens the result instead of faking precision.
4. **Posterior.** `exp(-misfit / 2) / A` over the grid (a log-uniform prior on the source strength, so a weak near source is
   not dismissed for an equally fitting strong far one). The mean is the estimate; the spread, plus the GPS uncertainty that
   survives smoothing (at least 0.6 x the reported accuracy: GPS error is correlated from fix to fix), times 1.6 is the
   radius.
5. **Straight walks.** A source beside a straight path has a mirror image on the other side that fits equally well; path noise
   alone would pick a side. When the smoothed path stays within max(6 m, 3 x the GPS residual) of its principal line, the
   estimate is put **on the line** and the distance from the line goes into the radius. A walk that really curves round the
   source resolves the side.
6. **Refusals** (`PeakUnavailable`): too few fixes or readings, GPS median worse than 12 m, user hardly moved (smoothed
   extent below max(3 m, 2 x GPS residual)), no reading above the background by 3 sigma, radius above 12 m. The UI then says
   why and offers *Try again*.

The accuracy on synthetic walks is in `PeakLocatorTest.accuracyDistribution_onRandomWalks` (300 walks, source 0 to 6 m
beside an 80 m path, 0.5 to 1.5 m/s, true lag 1 to 3 s against an assumed 2 s, GPS sigma 3 to 5 m, half of them with
correlated GPS error, net strength 200 to 1000 at 1 m): found 277 of 300; error median 3.5 m, p80 5.5 m, p95 9.3 m
(this includes the unknowable side of the path); along the path median 1.0 m, p95 3.0 m; the stated radius covered the
true source in 87 % of the found walks (median radius 6.1 m).

## Engine

`SurveyEngine` feeds `PeakSession` (rolling buffers) with every reading and fix; a hotspot `ENTERED` marks the episode
start and `EXITED` runs the locator once and publishes `SurveyState.peak` (`PeakInfo`): the estimate, why an on-demand
request failed, the pinpoint state. An estimate expires after 10 minutes and when it is marked as a find. On demand:
`requestPeakEstimate()` (long press on the Live status chip, or *Try again*).

*Mark as find* (`markPeakFind()`) creates a normal find at the estimated position with the radius as its accuracy, the
episode peak as its peak, and the same default visibility and privacy rules as every other find (exact location stays
private; sharing asks exact or approximate as usual). The earbud double tap is unchanged: it still marks a find at the
current position.

The persisted data model is untouched: no Room table, no migration. The estimate lives in memory only; the find it may
become is stored as any find.

## Announcement

Once per estimate, through the existing speech path (`GuidanceSpeech.PeakLocated`, en/cs/sk): "Peak about 6 metres behind
you." The direction uses the compass or the direction of travel over the last 8 s; without either it says "away". Skipped
while muted, when audio is not running or when *Say it in the earbuds* is off. No repetition.

## UI

- **Live card** (`PeakCard`): the sentence, "Estimated, within about 4 m", and *Navigate to* (opens the Map with the usual
  navigate card and compass arrow), *Pinpoint*, *Mark as find*, dismiss. Distance and direction are recomputed from the
  current position and heading as the user moves.
- **Master switch** (Settings > Alarms > Peak locator and precision finding, `AlarmConfig.peakLocatorAvailable`, default on):
  when off the chip, card and pinpoint are not offered on Live (the detector pill gets the chip's width back), the engine
  estimates nothing, a running pinpoint ends (the watch gets its final inactive message) and the other two rows are
  disabled. The effective state is `available && enabled`; `enabled` stays the quick toggle of the chip.
- **Status-row chip**: tap switches the locator on or off (the same preference as Settings > Alarms > Peak locator), long
  press estimates now. When off nothing is estimated, announced or shown.
- **Map**: `PeakMapPlugin` draws a dashed circle (the radius) and a ringed pin; a tap starts *Navigate to* with a *Mark as
  find* button on the card.
- **Pinpoint** (`PinpointScreen`, a full-screen overlay): current net rate as a percentage of the episode peak (net =
  reading minus background), the peak hold (best since the last reset, may exceed 100 %), hotter/colder/steady, "about as
  high as it gets" at 90 % of the best, an optional pitch that follows the reading, *Reset hold*, *Mark find here* (at the
  user's position, which is the pinpointed spot) and *Back to Live*. The percentage is not a live region (it changes twice a
  second); the hotter/colder text is.
- **Audio in pinpoint**: the existing variometer voice, with the synth `intensity` replaced by the (eased) share of the peak
  while the mode runs and the switch is on. It needs a sound mode with the variometer voice.

## History

Each accepted estimate is also written to the session as an event of kind `peak_estimate` (payload JSON: lat, lon, radiusM,
peakCps, backgroundCps, peakWallMs) in the existing events table: no Room schema change and no migration. The session
timeline lists it ("Estimated peak position") and the session map draws every estimate of the session as a dashed circle and
pin (`LocalSessionPeaks`, `PeakMapPlugin.updateAll`). It is an estimate and is never published or turned into a find by itself.

## Watch

A new Data Layer path `/fieldtick/pinpoint` carries `PinpointMessage` (version 1, 27 bytes, layout in `WearProtocol.kt`):
active, waiting, at the peak, percent, peak hold percent, hotter/colder/steady, hold dose rate, survey epoch. The phone sends it
about once a second while the pinpoint mode runs, and once more with `active = false`. It is a separate path, not new
`LiveFrame` bytes: an older watch ignores the unknown path, an older phone never sends it, and `LiveFrame` stays at revision 5.
`WatchAction.EXIT_PINPOINT` (ordinal 8, appended) lets the wearer leave the mode; an older phone ignores the unknown ordinal.
The watch shows a full-screen ring with the percentage, hotter/colder, "Max 88 %" and a Back button, and buzzes on a change to
warmer (one tick), colder after warmer (two soft ones) and at the peak (a firm double). A phone that stays silent for 6 s ends
the mode on the watch by itself. Not shown in ambient mode.

## Not done

- The alarm notification has no "Locate peak" action; the card on Live and the pin on the Map are the entry points.
- The pinpoint pitch does not force the variometer voice: it needs a sound mode that includes it.
