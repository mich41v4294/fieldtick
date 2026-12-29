# Dose comparisons

A measured dose (dose log total, session total) is shown next to everyday reference doses: "≈ 2.5× chest X-ray",
"≈ 8× transatlantic flight, one way". Everything is bundled: no network request, no remote data.

## Where it appears

- Dose log (`app/.../ui/doselog/DoseLogScreen.kt`): total since the start date, below the natural-background comparison.
- Session detail (`feature/sessions/.../ui/SessionDetailScreen.kt`): below the header tiles, for the session dose.
- One implementation: `FtDoseComparison` in `core/designsystem`. The table and the selection live in
  `core/model/.../dose/DoseReferences.kt` (pure Kotlin, unit-tested). Strings: `core/designsystem/.../strings_dose_comparison.xml` (en, cs, sk).
- Nothing is drawn for a dose that is zero, negative or not a number.

## Selection

`DoseReferences.compare(microSv, max = 3)`: every reference with a ratio from 1 to 1000 is a candidate (the occupational
limit at any larger ratio, so a huge dose still gets an answer). Each family (food, flight, natural background, medical,
limit) offers its candidate whose ratio is closest to 3× on a log scale; the best three are shown, smallest reference
first. Below one banana (0.1 µSv) the text is "Less than one banana". The expandable ladder lists all references plus the
user's dose in place, with bars on a log scale (0.1 µSv to 20 mSv, clamped). The text is the accessible alternative; the bars
are decorative. Counts use the "×" form ("≈ 8.3× …") instead of plural nouns, so Czech and Slovak need no plural forms.
Numbers go through `DoseFormat`, no-break spaces between number and unit. The values are approximate, so ratios and reference values
show two significant digits without trailing zeros (`DoseFormat.significant(v, 2, true)`, `approxDose`: "≈ 2.5×", "0.1 µSv",
"1.6 mSv"); only the user's own dose in the ladder keeps the app's usual three digits.

## Reference values

Typical effective doses of an average adult. The info button says they are approximate and that a detector's ambient dose
equivalent H*(10) is not the effective dose of an X-ray, scan or flight.

| Id | µSv | Value and source |
|---|---|---|
| BANANA | 0.1 | Banana equivalent dose: committed effective dose from the potassium-40 in one banana, about 0.1 µSv (ICRP ingestion coefficient for K-40 gives about 0.096 µSv; informal unit, in use by the Health Physics Society and university radiation-protection courses, e.g. Univ. of Groningen "banana equivalent dose" A-Z entry). |
| FLIGHT_HOUR | 4 | One hour at cruise altitude on a North Atlantic route, derived: SKYbrary "Cosmic Radiation" gives about 60 µSv for a return transatlantic flight (about 8 h each way); CDC "Air Travel" gives about 35 µSv for a one-way US coast-to-coast flight; a London to Japan study reports 6-7 µSv/h. Varies with altitude, latitude and solar activity. |
| DENTAL_XRAY | 5 | 0.005 mSv. RadiologyInfo.org (ACR/RSNA), "Radiation Dose from X-Ray and CT Exams", reviewed 15 April 2025. |
| NATURAL_DAY | 6.6 | World-average natural background 2.4 mSv/year divided by 365 days. UNSCEAR 2008 Report, Annex B (as quoted by the Japanese Ministry of the Environment radiation basics, EU Atlas of Natural Radiation). |
| TRANSATLANTIC_FLIGHT | 30 | Half of the 60 µSv SKYbrary "Cosmic Radiation" gives for a return transatlantic flight. The CDC "Air Travel" page (about 35 µSv coast to coast) is consistent. |
| CHEST_XRAY | 100 | 0.1 mSv. RadiologyInfo.org (as above); EPA "Calculate Your Radiation Dose" also implies 0.1 mSv (62 chest X-rays = 6.2 mSv). NRC "Doses in Our Daily Lives" gives 10 mrem. |
| MAMMOGRAM | 280 | Screening digital mammography 0.28 mSv. RadiologyInfo.org (as above). |
| HEAD_CT | 1600 | CT of the brain 1.6 mSv. RadiologyInfo.org (as above). |
| NATURAL_YEAR | 2400 | World-average natural background, 2.4 mSv/year. UNSCEAR 2008 Report, Annex B (see above). |
| CHEST_CT | 6100 | 6.1 mSv. RadiologyInfo.org (as above). |
| ABDOMEN_CT | 7700 | Abdomen and pelvis 7.7 mSv. RadiologyInfo.org (as above). |
| OCCUPATIONAL_LIMIT | 20000 | 20 mSv per year averaged over five years, the ICRP Publication 103 (2007) dose limit for occupational exposure; also the Euratom 2013/59 limit. |

## Decisions and open points

- Natural background uses UNSCEAR 2008 (2.4 mSv/year), the figure most readers know. A 2026 UNSCEAR evaluation of public
  exposure reportedly gives about 3.0 mSv/year for natural sources (seen only in a press-release summary, not confirmed
  from the report). Update NATURAL_DAY and NATURAL_YEAR together when the report text is checked.
- Left out: smoking and living in a brick or stone house. Smoking has no reputable whole-body effective dose (the 80 mSv/year
  figure is a local bronchial dose; a one-pack-a-day whole-body figure of 0.36 mSv/year comes from a secondary summary of
  NCRP data). A brick or stone house (about 0.07 mSv/year) appeared only in a DOE chart seen via search snippet.
- The artwork, layout and wording of the widely shared dose chart are not used; only public physical quantities.
