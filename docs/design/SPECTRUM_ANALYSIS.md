# Spectrum analysis (isotope identification and K/U/Th)

All results are INDICATIVE. FieldTick is not a certified instrument and nothing here is a laboratory analysis.

## Pieces (`core/signal`, package `app.fieldtick.signal.spectrum`)

| File | What |
| --- | --- |
| `SpectrumData.subtractBackground` | live-time normalised background subtraction, variances propagated |
| `SpectrumFilters.kt` | resolution-adaptive smoothing, SNIP baseline (LLS transform), Currie limits |
| `PeakFit.kt` | Poisson-weighted Gaussian + linear background fit (shared with the energy calibration wizard) |
| `LineLibrary.kt` | `AnalysisLibrary`: natural-chain, Cs-137, Am-241 lines from `IsotopeLibrary`, plus Co-60 and I-131 (NNDC NuDat 3 / LNHB) |
| `IsotopeAnalyzer.kt` | window fit of seven chain templates, confidence, per-line Currie evidence, `SnipPeakFinder`, `MainChain` |
| `KuthEstimator.kt` | K/U/Th window method with a user-calibrated stripping matrix |

`IsotopeClassifier` (the older K/U/Th/Cs-137 hint stored on rock measurements) is unchanged.

## Chain confidence

A chain is listed when its fitted amplitude is at least 3 sigma (4.5 sigma for man-made sources). HIGH needs 6 sigma, at least two
expected windows with at least 80 % consistent and a good chi-square; MEDIUM needs 4 sigma and two consistent windows (single-line
sources K-40, Cs-137, Am-241 reach at most MEDIUM, at 6 sigma); everything else is LOW. A poor global fit caps the result.

## K/U/Th

Gross counts (background subtracted, live-time scaled) in K 1370-1570, U 1660-1860 and Th 2410-2810 keV. Rates = M * (K %, eU ppm,
eTh ppm); M is calibrated by the user from at least three reference samples (least squares) or, until then, a rough built-in
default for the RC-110 / RC-103 class (order of magnitude, ground geometry, see `KuthDefaults`). The covariance includes the
U-Th correlation introduced by the stripping; the uncertainty of M itself is not included. Results are valid only in the geometry
used for calibration, and eU / eTh assume secular equilibrium.

## Total energy

`SpectrumEnergy` (`core/signal`) gives the energy the radiation deposited in the crystal, `E_tot = Σ counts_i ·
E(centre of channel i)`, and its rate `E_tot / live time` (real time when the live time is unknown). It is not a dose;
the dose rate comes from the detector.

- **Calibration.** The spectrum's active calibration: the in-app one when it is in use, else the detector's. On
  `SpectrumData` (internal convention) channel `i` is at `x = i`; from stored coefficients (`ofStored`, CSV) it is
  `E(i + ½)`. Both give the same sum (`SpectrumEnergyTest`).
- **Scope (one rule everywhere).** The whole measured spectrum: every channel, gross counts, whatever the zoom,
  smoothing or "− Background" view shows, the same as the Counts and cps tiles. While the plot shows the net spectrum,
  the tile says "Whole spectrum, before background subtraction". A net total is not shown: it goes negative where the
  background dominates and would not match the counts next to it.
- **Left out.** Channels whose calibrated energy is negative (a bad calibration, or an offset below 0 keV in the first
  channels); the info text says so. An uncalibrated spectrum (channel axis) shows no energy.
- **Display.** A tile under Elapsed / Live / Counts / cps with an info button: `DoseFormat.energy` (keV → MeV → GeV →
  TeV → PeV) and `DoseFormat.energyRate` (keV/s → MeV/s → …), at most three significant digits.
- **Export.** CSV only, as a comment line (see "Exports"). N42, RadiaCode XML and trip files are unchanged.

## Nuclide info sheet

Tapping an identified peak or marker (or a line row in the analysis card) opens an offline sheet with half-life, decay chain,
main gamma lines, typical sources and equilibrium notes; data and sources in [ISOTOPE_DATA.md](ISOTOPE_DATA.md).

## Main chain for labels

`IsotopeIdentification.mainChain()` returns chain + confidence or null. Records stored before this analysis only have the old
`SourceHint` / confidence names: `MainChain.fromStored(hint, confidence)` maps them to the same type.

## Peak fit (shared): `spectrum/PeakFit.kt`
```kotlin
PeakFit.fit(counts, seed: Double, halfWidth: Int, fwhmSeed: Double? = null, variance: DoubleArray? = null): PeakFitResult?
```
Gaussian on a linear background over channels `seed ± halfWidth`, Poisson-weighted Levenberg-Marquardt. Channel `i` is
centred at coordinate `i`. Result: `centroid`, `centroidSigma`, `sigma`/`fwhm`, `area`, `areaSigma`, `significance`,
`background`, `backgroundSlope`, `chi2`, `ndf`; uncertainties are 1σ from the covariance, scaled by √(χ²/ndf) when
χ²/ndf > 1. Null when the window holds no plausible peak. Callers: pick `halfWidth` ≈ 2.2 × expected FWHM in channels
(6..80), pass `fwhmSeed`, pass `variance` for background-subtracted data, and do not fit two overlapping lines with one
call (biased centroid). Tests: `calibration/PeakFitTest` (pull distribution of centroid and area).

## Energy calibration (`core/signal`, package `app.fieldtick.signal.calibration`)
- `ReferenceSource`: K-40, Th-232 chain, Ra-226 chain, Cs-137, Am-241, background, with the lines worth anchoring on,
  plus `emissions` (every line with ≥ ~1 % photons per decay of the chain, grouped by sub-chain `EmissionGroup`) and
  `disequilibria` (plausible sub-chain activity ratios). Energies agree with the isotope library and with LNHB/DDEP
  recommended data to ≤ 0.05 keV (K-40 1460.822, Pb-212 238.632, Tl-208 583.187 / 2614.511, Ac-228 911.20,
  Ra-226 186.211, Pb-214 295.224 / 351.932, Bi-214 609.312 / 1120.287 / 1764.494, Cs-137 (Ba-137m) 661.657,
  Am-241 59.5409 keV).
- `PeakAssigner`: finds each reference line's peak near the channel an existing calibration predicts (`find`, `findOne`,
  `refit` for manual placement, `merge` / `resolveConflicts`).
  - Resolution is measured, not assumed: the median fitted width of the capture's significant peaks (≥ 6σ) relative to
    the 8.4 % CsI(Tl) model rescales the model (`measuredResolution`, √E, clamped 0.2…1.8×), and the search is
    repeated with it. Widths are judged against it (`ODD_WIDTH` outside 0.6…1.6 and beyond 3σ of the fitted width), so
    NaI, GAGG, LaBr3 or CZT detectors are not flagged wholesale.
  - Crowding is predicted, not guessed from a fixed distance: `predictedPullKeV` fits a noise-free model of *all* the
    source's emissions (Gaussians at the measured resolution on a flat background) with the same `PeakFit` window as a
    real peak, in equilibrium and in each `disequilibria` scenario, and takes the worst centroid shift. A line pulled by
    more than 0.4 % of its energy is `CROWDED` (not pre-selected); a smaller pull is added in quadrature to the point's
    systematic uncertainty (`CalibrationPoint.systematicKeV`).
  - At CsI(Tl) resolution this excludes Ac-228 911.2 keV (merges with Ac-228 964.8 + 969.0 keV: 20.8 vs 25.8 photons
    per 100 decays, 58 keV away; a single-peak fit lands ≈ 20 keV high), background Bi-214 609.3 keV (Tl-208 583.2 keV
    26 keV away; ≈ −11 keV), Pb-214 295.2 / 351.9 keV (overlap each other) and Ra-226 186.2 keV (composite with
    U-235 185.7 keV and its 163/205 keV neighbours). With a LaBr3-class detector (3 % at 662 keV) 911.2 keV is resolved
    and pre-selected again. Verified on `ChainSynth` spectra (all chain lines, Compton continuum, escape peaks).
  - Disequilibrium scenarios: chemically separated thorium (welding rods, mantles) starts without Ra-228/Ac-228 while
    Th-228 follows thorium; by Bateman ingrowth (Ra-228 T½ 5.75 a, Th-228 1.912 a) the Ac-228 / Th-228-progeny ratio
    runs from 0 to a maximum of 1.21 about 8 years after separation, then back to 1 (scenarios 0.2 and 1.21). Uranium
    ores show radon loss or leaching (Ra-226 progeny × 0.3 or uranium head × 0.3). Soil K/U/Th ratios vary about
    threefold around the UNSCEAR 2000 (Annex B) population-weighted world averages K-40 420, Ra-226 33, Th-232 45 Bq/kg
    (as summarised by H. Vanmarcke, SCK·CEN, Table 1).
  - Merging captures that share a line (K-40 in salt and background; Bi-214 609.3 in ore and background): a manual
    placement wins, then a capture where the line is not crowded, then a pre-selected one, then the smallest energy
    uncertainty (statistics ⊕ pull) — never the crowded background fit just because it is more significant.
  - Manual placement refits with the resolution measured in that capture (`FinishedCapture.resolution`).
  - The Ra-226 source is uranium ore / radium, not uranium glass: refined uranium has no Ra-226 ingrowth for
    millennia (Th-230, T½ 75 000 a), so Pb-214/Bi-214 lines are absent there (its spectrum shows Th-234 63/93 keV,
    U-235 185.7 keV and Pa-234m 1001 keV).
- **What the peaks may change (kept terms).** A detector's curvature (a2, a3) belongs to its scintillator and
  electronics; a temperature or voltage drift changes gain and offset. Two peaks determine a line only, so refitting the
  curve with them invents one (a two-peak linear fit of a detector with a quadratic axis gave about −44 keV at
  channel 0). Therefore `CalibrationSession.fit` uses the calibration in effect as the base: **one peak** fits only the
  gain `g` in `E = a0 + g·(a1·ch + a2·ch² + a3·ch³)` (`CalibrationFitter.fitGainOnly`, `FitKept.GAIN_ONLY`, offset kept,
  curve scaled, warnings `FEW_POINTS` + `NARROW_RANGE`; the uncertainty of all coefficients is fully correlated through
  `g`; a3 of a cubic is not carried in the covariance); **two or more peaks, linear** fit a0 and a1 on
  `E − (a2·ch² + a3·ch³)` with the base's a2/a3 kept (`FitKept.CURVATURE`); **quadratic** (all of a0, a1, a2 free) is
  offered only with at least three peaks whose highest energy is at least four times the lowest
  (`CalibrationSession.quadraticPossible`), and suggested with at least four (one redundant). A cubic base keeps a3 in
  the linear and gain-only fits; only a quadratic fit replaces it. The wizard says which terms were kept
  (`ec_fit_kept_gain`, `ec_fit_kept_curve`). `LARGE_RESIDUAL` also fires when a point of 150 keV or more is more than
  3 % off, whatever its stated uncertainty (a badly placed marker has a wide position error that would excuse itself).
- `CalibrationFitter.fit(points, FitDegree, channels, base)`: weighted least squares with effective-variance weights: channel σ
  × local slope, plus a systematic `0.5 keV + 0.03 % · E`, plus scintillator non-proportionality
  `0.04 · E · exp(−(E/150 keV)²)` (CsI(Tl)/NaI(Tl) light yield per keV departs by several % from that at 662 keV
  below ~200 keV, which no polynomial in the channel follows; Dorenbos, de Haas, van Eijk, IEEE TNS 42 (1995) 2190),
  plus the predicted neighbour pull. The non-proportionality coefficient 0.04 is provisional (literature: CsI(Tl)
  light yield rises by up to ~20 % at 20 keV relative to 662 keV; no primary value at 59.5 keV was retrieved). With a
  synthetic +6 % / +10 % excess at 59.5 keV, including Am-241 in a quadratic fit with Th + Cs + K moves the 662, 1461
  and 2615 keV energies by < 0.1 keV, so Am-241 stays pre-selected. Returns coefficients with the full covariance (`energySigmaKeV(ch)` propagates it
  with correlations), residuals, χ²/ndf and `FitWarning`s. R² is kept for the record but is not a check: for
  calibration lines it is ≈ 1 even with a peak several keV off. Checks: `LARGE_RESIDUAL` (> 4σ and > 0.5 % of E),
  `HIGH_CHI2` (χ²/ndf > 5), `FEW_POINTS` (ndf = 0), `NARROW_RANGE` (span < 30 % of the axis, or outside the anchors,
  between 30 keV and the last channel, the propagated 1σ exceeds max(2 keV, 1 % · E)), `NOT_MONOTONIC` (blocks).
- `CalibrationSession`: wizard state. A read with another channel count (the detector's spectrum resolution was
  changed) leaves the capture untouched and reports `CaptureProgress.channelsChangedTo`; the wizard stops and offers
  "Restart measurement", which reads the detector again and starts over (earlier captures of the run are discarded).
  A capture is the difference of the detector's accumulated spectrum to its start;
  a detector reset during a capture keeps what was gathered (accumulation time going backwards = restarted from zero,
  otherwise the next segment starts at that read; `restarted` stays set). A new or discarded capture of a source drops
  the user's peak edits made on the old one.
  `snapshot()`/`restore()` carry the captures, the user's placements/switches and a running capture (continued from its
  last read, so nothing is counted twice) into a new session of the same size.
- Link losses (`app/.../ui/calibration/CalibrationController`): a run belongs to one detector (storage key). RECONNECTING,
  NO_DATA (5 s without a reading) or a stopped survey keep the page, sources, captures, peaks and a running capture
  (banner "Detector disconnected"; the capture shows as paused and reads nothing; time is the detector's accumulation
  time, so it does not advance). Reads that span a link loss are dropped. Another unit connecting never feeds the run
  (`otherUnit`, "Start over"). Writes and restores are refused while the link is down; a write or restore that ends
  without an answer is `UNCONFIRMED`: the backup is kept, nothing goes into the history, and the detector is read on
  reconnect (written values → recorded; values from before → backup dropped, FAILED; anything else → MISMATCH). The run
  (and a pending write) is saved to `calibration-wizard.json` at every step and every 15 s of a capture, restored for
  the same detector within 24 h, and dropped when the user leaves from the first page or starts over.
- `DriftCheck`: K-40 offset of a spectrum read with a given calibration (window ±max(2 FWHM, 8 %), ≥ 4σ peak; drifted =
  offset > 2σ and > 0.5 %).

### Channel convention

Two conventions are in use, and FieldTick converts between them at fixed boundaries:

- **Stored convention: ANSI N42.42 lower edge.** `E(x) = a0 + a1·x + a2·x² (+ a3·x³)` at channel position `x`, where "the
  first channel starts at 0.0". Channel `i` spans `[i, i+1)`; `E(i)` is its lower edge and `E(i + ½)` its centre.
  - It applies to the coefficients detectors report, the Room `spectra` rows, `energy-calibration.json` (v2), the
    coefficients written to a detector, and every export (N42, RadiaCode XML, CSV header, trip file).
- **Internal convention: channel centre.** `EnergyCalibration`, used by analysis, plot, `PeakFit`, the wizard's fit,
  isotope hints and K/U/Th, places channel `i`'s counts at `x = i`.
  - `EnergyCalibration.fromStored(e)` gives `c(x) = e(x + ½)`. Exact for any degree:
    - `c0 = e0 + e1/2 + e2/4 + e3/8`
    - `c1 = e1 + e2 + 3e3/4`
    - `c2 = e2 + 3e3/2`
    - `c3 = e3`
  - `toStored()` / `CalibrationFit.storedCoefficients` go back with `e(x) = c(x − ½)`. Coefficient σ are propagated with
    the full covariance (`Σ' = M·Σ·Mᵀ`).
  - The conversion happens in exactly these places:
    - `SurveyEngine.classify`;
    - the records view models (`SpectrumSeriesFactory.data`, live series, find classification);
    - `CalibrationController` (the old calibration given to the session, drift check, the fitted coefficients when shown, stored or written);
    - the CSV energy column.
  - The raw constructor and `SpectrumData.fromCounts(…, a0, a1, a2)` stay in the internal convention (tests, synthetic spectra).

**What the sources say.** Each was read from the primary source in December 2026.

- **ANSI N42.42-2011 schema** (NIST `n42.xsd`).
  - `CoefficientValues`: "E = T0 + T1*C + T2*C2 … C is the channel position". It allows "three and only three coefficient values".
  - `EnergyDeviationValues`: "C is the channel position (the first channel starts at 0.0)".
  - `EnergyBoundaryValues`: "the energy of the start of each channel … and the end of the last channel".
  - So under the standard, the polynomial at integer `C = i` is channel `i`'s lower edge.
- **SpecUtils / InterSpec** (sandialabs/SpecUtils).
  - `EnergyCalibration.h`, `polynomial_binning`: "uses the convention that the energy of the lower edge of the channel is given by" the polynomial.
  - A mid-channel polynomial is called "non-standard" there.
  - `SpecFile_radiacode.cpp` reads the RadiaCode XML `Coefficient` elements (and the spectrogram header floats) and
    passes them unchanged to `set_polynomial` (any number of terms; `PolynomialOrder` is ignored). So InterSpec shows
    RadiaCode's own XML exports, and FieldTick's N42 and XML, with the coefficients as lower edges.
- **radiacode-tools** (ckuethe; its author also wrote the SpecUtils RadiaCode reader).
  - `rc_files.py` `RcN42.generate_xml` writes a RadiaCode spectrum's calibration into N42 `CoefficientValues` unchanged.
  - `calibrate.py` fits `Polynomial.fit(chan, energy)` on integer channel numbers and does not say whether a number means an edge or a centre.
- **cdump/radiacode** (`src/radiacode/radiacode.py`).
  - `spectrum_channel_to_energy` returns `a0 + a1·n + a2·n²` for the integer channel number, with no ±½.
  - `set_energy_calib` packs `<fff` to `VS.ENERGY_CALIB`.
  - Neither says centre or edge.
- **RadiaCode Android app manual** (downloads.radiacode.com, RC-10x_Android.pdf).
  - §6.6: "E = a0 + a1·x + a2·x², where x is the channel number". The calibration procedure has the user mark peak tops
    on channels ("on channel 3 there was a peak with an energy of 32 keV, and on channel 66 … 662 keV").
  - §6.7: converting 256-channel spectra to 1024 channels, "the value of a0 does not change, a1 decreases by a factor of
    4, a2 decreases by a factor of 16".
  - That rule is exact only if `x` is a lower-edge position. With centre positions, a0 would have to move by
    1.5 fine channels, about 3.5 keV.
  - The procedure of pinning a peak top to an integer channel, on the other hand, reads as "channel `n` is at `E(n)`"
    (centre-like), to within the ±½-channel quantisation the manual itself mentions.

**Conclusion.**
- *What readers do* is determined: the standard, SpecUtils/InterSpec and radiacode-tools all treat these coefficients
  as lower edges and pass RadiaCode's coefficients through unchanged.
- *What the RadiaCode firmware or the vendor app intends* cannot be settled at the ±½-channel level from public sources:
  the 256→1024 rule points to edges, the peak-on-channel procedure to centres.
- Following the brief, FieldTick implements the standard-compliant reading. Detector coefficients are lower-edge
  coefficients, written unchanged everywhere, so FieldTick, InterSpec, radiacode-tools and the vendor's XML agree on
  the same file.

**What changed (calib-fix2).**
- Before, FieldTick evaluated the stored polynomial at the channel index, i.e. as a centre. Its plot, peaks and isotope
  hints therefore sat half a channel (`a1/2` ≈ 1.5 keV on an RC-110) *lower* than InterSpec shows the same N42 or XML file.
- The wizard's fitted (centre) coefficients were stored, exported and written to the detector unconverted. Readers then
  placed them half a channel too high.
- Both are fixed. The N42 writer was not shifting anything and still does not. Applying the centre→edge shift there,
  as suggested in calib-verify, would have made FieldTick and InterSpec disagree on the same vendor file.
- `energy-calibration.json` v1 files are migrated on read: only the coefficients of wizard records are shifted. The
  detector's own lists (`deviceCoefficients`, `deviceOriginal`, write/restore records) are device-native and unchanged.

**Consequence if the vendor really means centres.**
- Spectra from the detector's own calibration appear ½ channel (≈ 1.5 keV at 3 keV/channel) high in FieldTick, as they
  already do in InterSpec.
- A calibration written from the wizard would appear ½ channel low in the vendor app.
- Both are well below a CsI(Tl) FWHM (≈ 55 keV at 662 keV), but not negligible for a careful calibration.
- **Hardware check needed:** on a real RC-110, read a Cs-137 or K-40 spectrum with the factory calibration. Note the
  channel `n` of the peak top in the vendor app and the energy the app prints there. Compare it with `E(n)` and
  `E(n + ½)` from the coefficients the detector reports (`VS.ENERGY_CALIB`). Then write a FieldTick calibration and
  check that the vendor app shows 661.7 keV at the peak.

Sources:
- n42.xsd (ANSI N42.42-2011, NIST): https://www.nist.gov/document/n42xsd
- SpecUtils `EnergyCalibration.h`: https://raw.githubusercontent.com/sandialabs/SpecUtils/master/SpecUtils/EnergyCalibration.h
- SpecUtils `SpecFile_radiacode.cpp`: https://raw.githubusercontent.com/sandialabs/SpecUtils/master/src/SpecFile_radiacode.cpp
- radiacode-tools `rc_files.py`: https://raw.githubusercontent.com/ckuethe/radiacode-tools/master/src/radiacode_tools/rc_files.py
- radiacode-tools `calibrate.py`: https://raw.githubusercontent.com/ckuethe/radiacode-tools/master/src/calibrate.py
- cdump/radiacode `radiacode.py`: https://raw.githubusercontent.com/cdump/radiacode/master/src/radiacode/radiacode.py
- RadiaCode Android manual: https://downloads.radiacode.com/EN/RC-10x_Android.pdf (§6.6, §6.7)

Consistency check in the code: the built-in RC-110 simulator (`SimulatedRadiacode.channelFor`) bins a photon of energy
`e` into `floor(x)` with `E(x) = e`, i.e. the lower-edge convention. FieldTick used to show its lines half a channel
low; now they appear at their true energies.

**Exports.**
- **N42.**
  - Quadratic coefficients are written unchanged as `CoefficientValues`.
  - A cubic (KC761) cannot go into `CoefficientValues`, which allows three values. It is written exactly as
    `EnergyBoundaryValues` (the n + 1 channel edges) when they are non-negative and increasing, as the schema requires.
    Otherwise it is written as its best quadratic, with the exact cubic in a `Remark` of the `EnergyCalibration`.
  - `N42Reader` fits the edges back to a polynomial of up to third degree (exact for our tables). It restores the exact
    cubic from the remark only if the `CoefficientValues` are still that quadratic, so an edit by another program wins.
- **RadiaCode XML** gets four `Coefficient`s and `PolynomialOrder` 3 for a cubic.
- **CSV.**
  - The column is now `energy_center_kev` = `E(i + ½)`.
  - The header carries `calibration=a0;a1;a2[;a3]` and `calibration_convention=n42_lower_edge`.
  - A calibrated spectrum gets a second comment line `# total_energy_kev=…,energy_rate_kev_s=…` (see "Total energy"
    below; informational, no reader depends on it).
- **Trip files** carry a fourth `calibration` value only when a3 ≠ 0. Readers accept three or four.
- `import(export(x))` gives the same channel energies for N42 (quadratic, cubic via edges, cubic via remark), XML and
  trip files (`CalibrationExportTest`, `TripFormatTest`).

### Cubic calibrations (KC761)

- `EnergyCalibration` has `a3`. `channel(E)` inverts a cubic by bisection on each increasing stretch between the
  derivative's roots.
- `isIncreasing(channels)` checks the derivative at both ends and at its own extremum `x = −a2/(3·a3)` when that lies
  inside the range. A cubic can dip in the middle while increasing at both ends, and the old end-points-only check
  missed that.
- `Spectrum.of` keeps a3 (it was dropped). Plot, isotope hint, Room (`spectra.a3`, v18), exports and backups carry it.
- The wizard still fits at most a quadratic. A *quadratic* in-app calibration replaces *all* terms, so a cubic detector's a3
  becomes 0 deliberately (linear and gain-only fits keep it, see "kept terms") in FieldTick, in `SurveyEngine.readDeviceSpectrum`. The wizard says so (`ec_cubic_note`) and
  shows the old a3 next to the new 0. Adding a quadratic fitted on the old axis to the old a3 would be neither
  calibration.
- Writing to a detector with a cubic calibration is refused (`WriteRefusal.CUBIC_DEVICE`; the write section shows "not
  supported"). No such driver writes calibrations: KC761 command 0x64 is forbidden.

### Provenance of saved spectra

- Room v18 adds these columns to `spectra`, by an additive auto-migration (17 → 18): `a3`, `calSource`
  (`device` / `in_app`), `calId`, `calVersion`, `calCreatedWallMs`, `calDeviceCoefficients` (what the detector itself
  reported with that read) and `calStale`.
- `SurveyEngine.readDeviceSpectrum` fills `Spectrum.provenance`. Stale means the detector's coefficients differ from
  the record's `deviceCoefficients` (float32-aware tolerance 1e-6 relative). Snapshots and rock spectra store it.
- Old rows and imports without provenance read as "not recorded". Backups are the database file, so they round-trip
  it, and archives from v17 and older restore through the migration (`BackupOldSchemaRestoreTest`, `BackupRoundTripTest`).
- Exports carry it:
  - N42: measurement `Remark` `Calibration source: in_app v3 id=… made=… stale=false device=[…]`, read back by `N42Reader`;
  - CSV: `calibration_source=…` in the header;
  - trip files: `calibrationSource`, without the device coefficients and record id.
- The Spectrum screen shows a chip above the plot only while an in-app calibration is in use (live) or was in use
  (snapshot): "Calibrated in app · date", or "Calibration outdated · date" in the warning tone when stale. Live, it
  opens the wizard.

Device write (app): allowed only from the open, confirmed dialog, once (repeated taps ignored), with the driver
capability, a known unit and a fit without `LARGE_RESIDUAL`, `HIGH_CHI2` or `NOT_MONOTONIC` (`WriteProblem.POOR_FIT`);
applying inside FieldTick asks first when the fit has any warning. Right before writing, the detector's coefficients
are read again (same unit); if they differ from what the dialog showed nothing is written and the dialog's values are
refreshed. They are then saved as the backup *durably* (`CalibrationStore.backupDeviceOriginal` → `NOT_SAVED` when the
file cannot be written, and then nothing is sent). The calibration file is written to a synced temp file then renamed
(it holds the only backup of the detector's original coefficients).

Statistical check of the stated uncertainties (40 random true calibrations, Th + Ra + Cs + K, realistic chains): the
energy pulls at five channels have SD 0.72 (the ± shown is conservative by ~1.4× because the 0.5 keV + 0.03 %
systematic floor is not in the synthetic data) and mean −0.6σ (≈ 0.05 % residual centroid bias from the continuum
under the peaks, inside the systematic floor); 100 % lie within 3σ.

Persistence and the detector write gate are in `core:detector` (`detector/calibration/`): `CalibrationStore`
(versioned history, undo stack, backup of the detector's original coefficients, drift log; JSON
`fieldtick.energy-calibration` v2, coefficients in the stored convention; a failed save is the observable
`saveFailed` flow, shown in the wizard as an error banner with "Try again") and `CalibrationDeviceWrite` (capability, explicit confirmation, known unit, backup,
degree and monotonic checks; builds a calibration-only `RestoreSettings`). `SurveyEngine` replaces the detector's
a0..a2 of every spectrum read with the active in-app calibration (`SpectrumCalibrationSource`), so plot, isotope hint,
snapshots and exports share one energy axis. Background subtraction for the isotope hint is channel by channel
(`SpectrumData.subtractBackground`), so a background saved under another calibration of the same detector is still
aligned.

Reference data: LNHB/DDEP recommended data, "Nucleide-Lara" tables (http://www.lnhb.fr/nuclides/<nuclide>.lara.txt:
K-40, Ac-228, Pb-212, Ra-224, Tl-208, Ra-226, Pb-214, Bi-214, U-235, Pa-234m, Cs-137, Am-241). Tests:
`calibration/ChainCalibrationTest` (reference energies, predicted crowding, biases on realistic chains, resolution
3/6/12 %, centroid pulls, 40-seed end-to-end coverage of the propagated uncertainty, wrong-line detection,
non-proportional scintillator, extrapolation, NaN/empty input), `CalibrationFitTest`, `CalibrationSessionTest`.

## Spectrum along the walk

While a session records and the detector reads spectra (`Capability.SPECTRUM`), the engine stores the spectrum along the walk
(Settings > Map: "Spectrum along the walk", on by default, interval 10 to 60 s in steps of 5, default 20 s). Nothing leaves the phone; a spectrum
carries no location, so the slices are tied to the session by their times only. See `SpectralTrackRecorder` (`app/engine`), `SessionSpectrumRow`
(`session_spectra`, schema v21, docs/DATABASE.md) and `SpectralTrack` / `Spectrogram` (`core/signal`).

**What is stored.** One row per slice: the counts the detector gathered between two reads (the difference of its spectrum, so the rows of a walk add up to the spectrum
gathered during it), start and end time, the detector's live time of the slice, the calibration in effect (`a0..a3`, stored convention) and a flag for "the detector's
spectrum was reset before this slice" (the counts since the reset are kept, the same rule as the calibration wizard). The first read of a recording only sets the baseline,
because the detector's spectrum holds everything since its last reset, not this walk, so the first slice comes after two reads. The BLOB is `SpectrumCodec` (zig-zag varint
of neighbour deltas, raw deflate when smaller), a 1024-channel slice of a quiet walk is a few hundred bytes. A calibration change inside one slice is not tracked (the row
carries the calibration of its last read). A session keeps at most 6 000 slices (about 33 h at 20 s); later slices are dropped, never old ones.

**Size** (`SessionSpectrumSizeTest`, synthetic ground spectra, 1024 channels, row overhead about 90 bytes): see the measured table in docs/DATABASE.md. A 4 h walk at the default
interval is well under a megabyte. Slices go into the database file, so backups carry them; they are not part of trip files (the trip format has no field for them yet).

**Live data first.** The RadiaCode client serialises commands, so a spectrum read holds the link and the DATA_BUF poll waits behind it (the detector keeps buffering its
records: readings are delayed, never lost, `SpectrumReadCostTest`). On the byte-level simulator the format-1 reply for a walk spectrum is about 0.5 to 1.2 KiB: 26 to 62 notifications
at the default 20-byte payload, 3 to 6 at 244 bytes. The simulator has no BLE timing model, so the duration is an estimate (bytes over the throughput of the connection) that has to be
confirmed on an RC-110; the recorder therefore measures every read. Rules (`SpectralTrackRecorder`, `SurveyEngine.spectralBlocked`): no read during an alarm of any level, a hotspot,
a rock measurement, another bulk transfer or a manual spectrum read, while the link is not connected, or while the newest reading is older than 2.5 s (twice the detector's own
interval when longer); a read that has to wait is retried every second, never dropped, and its slice simply covers the wait. A read slower than 2.5 s doubles the interval (up to 4x)
and three fast reads halve it again; a failed read backs off exponentially up to 5 min. The no-data watchdog already ignores the time of successful bulk transfers
(`DeviceSession.pausedMsSince`, capped at 10 s), so a read never raises "no data". The detector's accumulated spectrum (`SPECTRUM`, not `SPEC_ACCUM`) is read, so a manual reset
in the Spectrum screen is seen as a reset.

**Analysis** (`SpectralTrack`, indicative only): `sum` adds the slices whose midpoints lie in a range (other calibrations are rebinned by energy overlap); `shares` takes the gross
K, U and Th window counts (no background, the walk's own surroundings are the background), solves them with the rough built-in sensitivities (`KuthDefaults`) and reports each source's
own-window signal as a share, or nothing when the live time is under 40 s or the strongest signal is under 3 sigma; `along` merges neighbours until 60 s of live time so quiet
stretches borrow strength. eU and eTh assume secular equilibrium and the ground geometry of the defaults.

**Screens.** Session detail: the spectrogram under the dose chart (time on the chart's axis, energy up, log colour; tap or drag moves the playback cursor and the map marker, the
cursor's slice is drawn below), "Pick a stretch" (drag) or Start here / End here (at the cursor, which the map moves too) for the spectrum of a stretch (summed spectrum, live time,
counts, rate, K / U / Th shares; "Open in Spectrum" saves it as a spectrum of the walk, where the isotope hints and peaks are) and "Track colour: Dose rate | U / Th / K" for the map
(Okabe-Ito blue K, orange U series, reddish purple Th series, grey = too few counts). `.rcspg` export is in the overflow menu, import in the Import hub (docs/IMPORT_FORMATS.md).
