# FieldTick Rock Protocol v1

A standard way to measure radioactive rocks and minerals with a supported pocket radiation detector (including RadiaCode RC-10x / RC-110, Raysid, Atom, KC761 and other FieldTick drivers), so that finds can be **compared fairly between people and detectors**. Detector capabilities determine which optional steps, such as spectrum capture, are available; the small-CsI limitations below still apply.

The app implements this protocol as the **Standard rock measurement** wizard: Live → split-button menu, or Finds → (?) → *Start a standard measurement*. Code: `core/signal/.../RockProtocol.kt` (rules and limits), `app/.../engine/SurveyEngine.kt` (counting and saving), `feature/live/.../rock/` (wizard and help screen). Every measurement stores `protocolVersion = 1` and its compliance flags (schema v3, `rock_measurements`).

> **Scope, plainly.** A 1–3 cm³ CsI crystal held against a rock can rank rocks reproducibly by *net contact dose rate*. It **cannot** give uranium or thorium grades (ppm, %) and it is not a laboratory analysis. See [What is not viable](#4-what-is-not-viable).

---

## 1. The protocol (field card)

| # | Step | Rule | What it guards against |
|---|---|---|---|
| 1 | **Prepare** | Take the detector **out of its protective case**. Put the specimen in a **thin plastic bag**. Use gloves for crumbly or dusty minerals. | Case: it adds a few mm of distance, which changes contact readings strongly (§3.3). Bag: contamination of the detector and hands. A bag has a negligible effect on the reading. |
| 2 | **Background, 60 s** | Measure at the measuring place, holding the detector the way you will hold it during the measurement. Keep all specimens (bagged finds included) **≥ 5 m away**. Re-measure when it is **older than 30 min** or when you move to another place. | Local background varies by a factor of 2–3 between sites and over short distances on dumps, and radon progeny vary with time. The automatic background is biased by the search around the rock (§3.4). |
| 3 | **Find the hottest spot** | Sweep slowly over the bagged specimen with the **sensor mark** facing it. Follow the ticks and the "× background" bar. The app keeps the peak. | Specimens are inhomogeneous: the result must describe a defined spot, not a random one. |
| 4 | **Place** | **Specimen:** press the sensor mark (the crystal position marked on the case) flat onto the hottest spot.<br>**Outcrop/boulder** (face ≥ 50 cm across): lay the detector flat on the most active flat area. | A reproducible contact geometry (§3.1–3.2). The two geometries are never compared with each other. |
| 5 | **Count ≥ 180 s** | Don't move anything. The app counts **at least 180 s of accumulated time** (after a 2–20 s warm-up that is discarded). It continues until the gross rate's relative 1σ is **≤ 3 %**, and stops at **10 min** at most. A rock-only spectrum is saved alongside. | Counting statistics (§3.5). A fixed minimum time is also what handheld assay practice recommends ("all users wait for full completion"; RS-125 manual, p. 8). |
| 6 | **Repeat (recommended)** | Lift the detector, place it again on the same spot, and count again. The two results should agree within **20 %** or within 2σ. | Placement reproducibility. This is the dominant uncertainty, larger than counting statistics (§3.2). |
| 7 | **Save** | Add a photo and a note. The result is linked to a find with GPS. | Traceability. |

**What gets ranked:** the **net dose rate at contact**, µSv/h ± 1σ: the detector's energy-compensated dose rate minus the background. Only **standard** measurements are ranked, and only against others of the same geometry.

### Compliance flags (stored as a bit mask; the bit numbers are permanent)

| Flag | Blocking? | Meaning |
|---|---|---|
| `CASE_ON` | yes | The case was not removed. |
| `BACKGROUND_UNKNOWN` | yes | There was no background, so "net" would be gross. |
| `BACKGROUND_NOT_CAPTURED` | yes | Only the automatic estimate was available. |
| `BACKGROUND_STALE` | yes | The captured background was more than 30 min old when counting started. |
| `TOO_SHORT` | yes | Less than 180 s was accumulated (stopped early, or data gaps). |
| `MOVED` | yes | The rate changed during counting (see §3.6). |
| `INTERRUPTED` | no | There were data gaps. Only the time with data counts towards accumulation. |
| `PRECISION_NOT_REACHED` | no | The 10 min limit was reached before 3 %. This happens with weak rocks or small detectors. |
| `NOT_SIGNIFICANT` | no | Net is below 3σ, so the rock is indistinguishable from background. This is a valid low result. |
| `HIGH_RATE` | no | More than 20 kcps; dead time and pile-up may cause under-reading (§3.7). |
| `NOT_BAGGED` | no | Contamination risk only. |
| `SPECTRUM_MISSING` | no | The detector supports spectra, but no rock-only spectrum was stored. |
| `OFF_HOT_SPOT` | no | The sensor mark was not confirmed on the hot spot, or the counted rate was below 50 % of the search peak. |

A **standard** measurement is one with no blocking flag. Measurements with blocking flags are still saved and shown, but the leaderboard hides them by default (there is a toggle to show them).

---

## 2. What is viable with a small CsI detector

| Quantity | Viable? | Notes |
|---|---|---|
| Net contact dose rate, µSv/h | **Yes, primary metric** | A spectrometer can convert its spectrum to dose rate with energy-dependent weighting; a count-rate-only driver uses its documented sensitivity and is labelled estimated. RadiaCode specifies ±15 % (RC-10x manual, p. 5), but that figure is not a universal calibration guarantee. The app adds a 15 % heuristic systematic when it compares *different models* (`Lists.CROSS_DEVICE_SYSTEMATIC`). |
| × background | Yes, secondary | The ratio is site-dependent: the same rock reads "×40" on granite and "×80" on sediment. Use it for the find, not for ranking. |
| Net cps | Yes, raw data only | It is detector-dependent. An RC-110 counts about 2.5× an RC-103 in the same field (77 vs 30 cps per µSv/h at Cs-137; radiacode.com/100-series). It is never used for ranking. |
| U / Th / K "signature" | **Indicative** | Fitted from the standard windows K 1370–1570, U (Bi-214) 1660–1860 and Th (Tl-208) 2410–2810 keV, plus low-energy line groups. The app stores the window net rates, the component shares and a confidence. With 3 min on a weak rock, the 1764/2614 keV windows hold only tens of counts, so the stored confidence says LOW or INSUFFICIENT rather than the protocol lengthening the count. |
| eU / eTh ppm, K % | **No** (§4) | This needs calibration pads and an "infinite" 2π source. |

---

## 3. Rationale (evidence and reasoning)

### 3.1 Two geometries: why outcrops are the comparable ones
Ground gamma-ray spectrometry measures in **2π "infinite source" geometry**: a detector on a flat rock surface that extends far enough in all directions. Calibration factors for K / eU / eTh apply only in that geometry. Near a cliff the count rate increases by about 50 % ("3π"), and in a trench it approaches 4π (Killeen 1979, p. 168).
- **How much rock contributes.** About 90 % of the 2.62 MeV signal comes from roughly the top 30 cm under a portable detector (Killeen 1979, Fig. 10C.8, after Løvborg et al. 1969; read off the figure, approximate). Handheld assays are said to average a circle about 1 m (3 ft) across (RS-125/230 manual, App. A, p. 47).
- **So, OUTCROP geometry:** a face ≥ 50 cm across and lying flat gives readings that hardly depend on the rock's size. This is the closest a pocket detector gets to an assay.

**Hand specimens are small sources.** Killeen (1979, p. 168) notes that a hand specimen of 1 % U₃O₈ ore "will produce a much lower count rate than a rock outcrop averaging 1 per cent U₃O₈, even if the detector is located at the same distance". The contact reading of a specimen therefore depends on:
- its **size and shape**, and
- the **position of the crystal** relative to the hot spot.

The SPECIMEN geometry fixes the second (sensor mark on the hottest spot, flat, no case). The first is recorded with the photo. Specimen results rank "which spot is hottest at contact", not "which ore is richest".

### 3.2 Contact geometry: inverse-square is meaningless here
At contact the source is millimetres from the crystal: the 14 mm RC-110 crystal sits a few mm under the case surface. The point-source 1/r² law does not apply at that range: the crystal subtends a large and strongly varying solid angle, and finite crystal size and self-absorption dominate.
- **Small placement errors matter.** A 1–2 mm change in stand-off or a few mm of lateral offset from the hot spot can change the reading by tens of percent. This is our estimate from solid-angle geometry, not a measured value.
- **So placement, not counting, limits reproducibility.** That is why the protocol fixes the geometry, why the sensor mark (the crystal position marked on the case; RC-10x manual, p. 3) is used as the contact point, and why a **repeat placement** with ≤ 20 % agreement is recommended. The 20 % is a pragmatic tolerance set by us, not a literature value.
- **Readings at a distance** (e.g. "at 1 m") are for safety, not ranking: for weak specimens they are indistinguishable from background.

### 3.3 Protective case and bag
A silicone case is about 2 mm thick, density about 1.2 g/cm³, and attenuates photons only slightly: about 2 % at 662 keV and about 4 % at 100 keV. This is our estimate using water-like mass attenuation coefficients; we found no RadiaCode data.

The real effect is **stand-off**. The extra ~2–3 mm from crystal to rock cuts contact count rates of small specimens far more than attenuation does (§3.2), and the size of the cut depends on the specimen. It cannot be corrected with one factor, so a measurement with the case on is **non-standard**, not "corrected".

A thin polyethylene bag (≈ 50 µm) adds negligible attenuation and stand-off.

### 3.4 Background
- **Variability.** Terrestrial background differs by site and by the metre on mine dumps. Radon progeny (Bi-214 is a radon daughter) vary with weather and time of day. Radon is "the most difficult background" in uranium-window work (Grasty 1979, p. 155).
- **Freshness rule.** Background must be measured at the place, in the same hand position, with specimens ≥ 5 m away, and refreshed every 30 min. The 5 m and 30 min are pragmatic choices, not literature values.
- **Why the automatic estimate is not allowed.** The app's automatic background is a rolling robust estimate. While you search around a hot rock, that estimate is contaminated, so the protocol requires an explicit capture.
- **Why 60 s.** The variance-optimal split of counting time is t_b / t_s = √(R_b / R_s) (Knoll 2010, ch. 3; the page was not verified). For a rock at 10× background counted 180 s, that gives t_b ≈ 57 s (`CountingPlan.optimalBackgroundTimeS`), so a 60 s background is near-optimal for the rocks people care about.
- **Limitation.** The app stores the background's age but not where it was captured, so "background from another place" can only be enforced by age.

### 3.5 Counting time: is 3 minutes enough?
Poisson statistics give σ/N = 1/√N: 1000 counts give ±3.2 % (Killeen 1979, p. 172). The net uncertainty adds both terms: σ_net = √(σ_R² + σ_B²).

| Detector, situation | Gross rate | 180 s gives | Net 1σ (with 60 s background) |
|---|---|---|---|
| RC-110 at background (~0.12 µSv/h) | ~9–10 cps | ~1700 counts, ±2.4 % gross | n/a |
| RC-110, rock at 2× background | ~20 cps | ±1.7 % gross | **±5 %** net |
| RC-110, rock at 10× background | ~95 cps | ±0.8 % gross | ±1 % net |
| RC-103, rock at 1.3× background | ~4 cps | ±3.7 % gross | → the protocol extends to ~280 s for 3 % |

The table values come from `CountingPlan`; see `RockProtocolTest.countingPlan`.

**Conclusion:**
- **3 min is enough for ranking.** For anything above about 2× background, counting statistics (≤ 5 %) are already smaller than the placement uncertainty (§3.2).
- **Weak rocks and small crystals count longer.** The extension to 3 % covers them, up to 10 min.
- **Matches handheld assay practice.** The RS-125 manual offers 120 s by default and calls 180 s "good quality" (p. 7).
- **Detection limit.** For "is it above background" the app uses 3σ, close to Currie's (1968) L_C = 2.33 σ_B / L_D = 4.65 σ_B framework.

When a driver supplies device-filtered rates, the app credits only time actually covered by data and discards a warm-up based on the driver's declared filter/interval so that pre-rock counts are excluded. Push, polling and audio drivers use their own nominal intervals; the protocol does not assume that every detector updates at 2 Hz.

### 3.6 Movement detection
The accumulated time is cut into blocks of at least 20 s, and at least 2 device filter lengths, because consecutive samples are autocorrelated. The phone is not attached to the detector, so its accelerometer can't help.

A measurement is flagged `MOVED` when **both** conditions hold:
- a block mean deviates from the overall mean by more than 4 Poisson σ, and
- it deviates by more than 15 %.

Both are required. At thousands of cps a 1 % gain drift is many σ, while at background a 20 % swing is noise.

In simulation (`RockProtocolTest`): there were no false alarms across 10 runs at RC-103 background levels or at 15 kcps, and a halving of the rate after 100 s is detected.

### 3.7 High rates, temperature, battery
- **Dead time and pile-up.** These make detectors under-read at high rates. Keep losses below 10 % (Killeen 1979, pp. 173–174, which also notes 3.20 MeV sum peaks for Th-rich samples close to the detector).
  - We found no published RadiaCode dead time. The RC-110's dose-rate range ends at 400 µSv/h (about 30 kcps), so the protocol notes `HIGH_RATE` above 20 kcps. This threshold is our inference, not a spec.
- **Temperature.** CsI(Tl) light output and therefore gain depend on temperature. The detector stabilises its energy scale internally (operating range −10…+45 °C; RC-10x manual, p. 5). No independent drift data was found.
  - Practical rule: let a cold detector warm up in a pocket before spectroscopy. The dose rate is less sensitive than peak positions.
- **Battery.** No effect on readings was documented. The protocol does not depend on it.

### 3.8 Spectroscopy (when the detector supports it)
- **Rock-only spectrum without a reset.** The detector keeps accumulating its own spectrum, so the app reads it **at the start and at the end** of counting and stores the difference: the spectrum of the measurement only.
  - This deliberately differs from "reset the spectrum at the start": the result is the same, but it does not wipe a spectrum the user is accumulating on the device.
- **Classification.** The rock-only spectrum is background-subtracted when a background spectrum exists and is classified in the IAEA/GSC windows (Grasty 1979, Table 10B.8: K 1.37–1.57, U 1.66–1.86, Th 2.41–2.81 MeV) plus low-energy line groups.
- **What is stored.** Window net rates, U/Th/K shares and the confidence.
- **Equilibrium caveat.** "U" means **Bi-214, a radon daughter**. It reflects uranium only if the U-238 chain is in equilibrium. Crushed or freshly broken samples can lose radon and need about 3–4 weeks to regrow (Killeen 1979, pp. 166–168). That is why results are "U-series", "eU" at best, and indicative.
- **Detectors without spectra.** A detector without spectroscopy (driver capability `SPECTRUM` absent) skips this step. That is not a compliance failure.

### 3.9 Comparing across detectors and people
- The ranking key is net µSv/h at contact from **standard** measurements, with ±1σ.
- Two finds are called different only when they differ by > 2σ_combined. When the detector models differ, a 15 % cross-device heuristic systematic is added. It is inspired by the ±15 % RadiaCode dose-rate specification, not a calibration measurement shared by every supported detector.
- Specimens and outcrops are separate geometries. The leaderboard ranks standard measurements in two sections ("Hand specimens", "Outcrops"), each with its own ranks. The wizard's "#n of N" counts only measurements of the same geometry, and every row is labelled with its geometry.
- **Gap:** the find-vs-find Compare view does not yet warn when the two geometries differ.

---

## 4. What is not viable
- **Grades (ppm U, ppm Th, % K).** These need instruments calibrated on transportable pads (Grasty, Holman & Blanchard 1991, GSC Paper 90-23; Løvborg 1984, Risø-M-2456) and measured in 2π geometry on large outcrops.
  - Even then they are *equivalent* concentrations, because equilibrium is assumed (Killeen 1979, p. 168; IAEA TECDOC-1363, 2003).
  - A pocket CsI on a hand specimen gives neither the calibration nor the geometry. Grades are not computed, on purpose.
- **Absolute activity (Bq) of a specimen.** This needs an efficiency calibration for that shape and size.
- **Comparing a specimen reading with an outcrop reading**, or reading a small specimen as "low grade". A small piece of rich ore can read lower than a large piece of poorer rock.
- **Ranking measurements taken with different hardware setups** (case on or off, different contact faces).

---

## 5. Safety
- **Hands.** Contact dose rates of strong specimens (tens of µSv/h and more) are dose rates *to the hand*. Handle hot specimens briefly, in bags, and never carry them in pockets.
- **Ingestion and dust.** Uranium minerals are also chemically toxic and often friable.
  - Don't eat, drink or smoke while handling them.
  - Wear nitrile gloves, wash your hands, and keep specimens bagged (NPS Conserve O Gram 11/10, 2006).
- **Radon.** Uranium-bearing specimens emanate radon, which builds up to equilibrium in closed cabinets.
  - Store specimens ventilated to the outside, away from bedrooms and living areas, and label them (NPS 2006). The UK reference is Dixon (1983), NRPB-R131 (not reviewed here).
- **Legal.** Czech radiation-protection law is the Atomic Act 263/2016 Sb. We found no collector-specific rule. For large collections or very active material, ask SÚJB or SÚRO.
- **Access.** Respect mine-dump access restrictions and protected sites (e.g. Jáchymov).

---

## 6. Parameters (defaults in `RockProtocolLimits`)

| Parameter | Value | Source / reason |
|---|---|---|
| Minimum counted time | 180 s | RS-125 "good quality" level; ≤ 5 % net at 2× background (§3.5) |
| Precision target (gross 1σ) | 3 % | about 1100 counts |
| Maximum time | 600 s | Field practicality; flagged `PRECISION_NOT_REACHED` |
| Background capture | 60 s | Optimal time split for about 10× background rocks (§3.4) |
| Maximum background age | 30 min | Pragmatic (radon variability, moving around) |
| Movement test | > 4σ and > 15 % per block of ≥ 20 s | §3.6 |
| High-rate note | 20 kcps | Inferred from the RC-110 range (§3.7) |
| Off-hot-spot note | counted rate < 50 % of search peak | The search peak is a noisy maximum, so the threshold is generous |
| Repeat tolerance | 20 % or 2σ | Placement reproducibility (§3.2) |
| Cross-model systematic | 15 % | RadiaCode dose-rate accuracy spec |

Changing any rule in a way that makes results incomparable requires bumping `RockProtocol.VERSION`.

---

## 7. References
Facts marked "secondhand" were seen only in summaries; the rest were read in the cited source.

1. Grasty, R. L. (1979). *Gamma ray spectrometric methods in uranium exploration – theory and operational procedures.* In Hood, P. J. (ed.), Geophysics and Geochemistry in the Search for Metallic Ores, GSC Economic Geology Report 31, 147–161. (Windows: Table 10B.8; radon: p. 155.)
2. Killeen, P. G. (1979). *Gamma ray spectrometric methods in uranium exploration – application and interpretation.* Same volume, 163–229. (eU/equilibrium pp. 166–168; geometry p. 168; statistics p. 172; dead time pp. 173–174.)
3. IAEA (2003). *Guidelines for radioelement mapping using gamma ray spectrometry data*, IAEA-TECDOC-1363, Vienna. §4.1 Portable gamma ray spectrometry. (Windows confirmed via secondary citation; the PDF was not machine-readable for us.)
4. Radiation Solutions Inc. (2015). *RS-125/230 User Manual*, Rev 1.05. (Assay times p. 7; fixed-time standardisation p. 8; geometry App. A p. 47.)
5. Grasty, R. L., Holman, P. B., Blanchard, Y. B. (1991). *Transportable calibration pads for ground and airborne gamma-ray spectrometers*, GSC Paper 90-23.
6. Løvborg, L. (1984). *The calibration of portable and airborne gamma-ray spectrometers – theory, problems, and facilities*, Risø-M-2456. (Bibliographic only.)
7. Currie, L. A. (1968). *Limits for qualitative detection and quantitative determination.* Analytical Chemistry 40(3), 586–593.
8. Knoll, G. F. (2010). *Radiation Detection and Measurement*, 4th ed., Wiley, ch. 3 (counting statistics, optimal time division).
9. RadiaCode. *RC-10x Device Manual* (2024, fw ≥ 4.11) and *100-series specifications*, radiacode.com. (Sensor location p. 3; ranges p. 5; RC-110 77 cps/µSv/h, 8.4 % FWHM; RC-103 30 cps/µSv/h.)
10. Strati, V. et al. (2015). *Uranium distribution in the Variscan Basement of Northeastern Sardinia*, arXiv:1512.02484. (In-situ NaI practice, 300 s, error sources.)
11. McDonald, G. (2006). *Radioactive Minerals*, NPS Conserve O Gram 11/10. (Handling and storage, radon.)
12. Dixon, D. W. (1983). *Radiation hazards to collectors of geological specimens containing natural radioactivity*, NRPB-R131. (Cited via ref. 11; not reviewed.)

**Not found or unverified:** RadiaCode dead time and maximum count rate, silicone-case attenuation data, temperature drift data, peer-reviewed RadiaCode-versus-HPGe comparisons, and Czech collector-specific regulation.
