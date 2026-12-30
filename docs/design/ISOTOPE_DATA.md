# Isotope facts (offline nuclide info sheet)

Tapping an identified peak or an isotope marker in the spectrum, or a line row in the analysis card, opens a bottom sheet
with half-life, decay mode, the strongest gamma lines, the decay chain with the nuclide marked, typical sources in plain words
and, where it matters, a note on secular equilibrium. Everything is bundled: **no network request, nothing leaves the phone**.
The sheet is background information from published nuclear data, not an assessment of a situation and not health advice
(the sheet says so).

## Where it lives

| Piece | File |
| --- | --- |
| Data model and data (`NuclideCatalog`: `chains`, `all`, `gammaLines`) | `core/signal/.../spectrum/NuclideFacts.kt` |
| Gamma lines | not duplicated: taken from `AnalysisLibrary` / `IsotopeLibrary` (the identifier's own tables), so the sheet and the peak labels cannot disagree; `extraLines` only for nuclides the identifier does not report (Cs-134, Be-7, Pa-234m) |
| Half-life formatting | `UnitFormat.halfLife` (`core/model`): "26.9 min", "1600 y", "4.47 × 10⁹ y" (Czech/Slovak "r."), NBSP |
| Sheet | `feature/spectrum/.../IsotopeInfoSheet.kt` (design-system `FtModalSheet`, `FtRowGroup`, `FtSection`, `FtTag`) |
| Strings | `feature/spectrum/src/main/res/values*/strings_isotope.xml` (`sp_iso_*`, en/cs/sk) |
| Tests | `NuclideFactsTest` (data integrity), `UnitFormatTest.halfLifeLadder`, `IsotopeInfoTest`, `IsotopeInfoScreenshotTest` |

Model: a `DecayChain` is an ordered list of `ChainStep` (nuclide, half-life in seconds, decay modes, optional branch share) plus
`stableEnd`. A `NuclideFacts` entry names the chain, the source kinds (one plain-words sentence each in the UI), an optional
`EquilibriumNote` and the gamma-line adjustments. Half-life and modes are read from the chain step (one place). Side branches
below about 1 % are left out; the 64 % Bi-212 branch via Po-212 is not drawn (Bi-212 → Tl-208 shows its 35.9 %). The Am-241 chain
is cut after Np-237 (`truncated`).

Gamma intensities are photons per decay **of the nuclide itself**. The libraries store photons per decay of the chain parent in
secular equilibrium, so `parentFeed` divides them back (Tl-208: 0.359).

## Sources and licences

| Data | Source | Licence / terms |
| --- | --- | --- |
| Half-lives, decay modes, branches | LNHB/CEA "Table de Radionucléides" (DDEP) evaluations; ENSDF via NNDC NuDat 3 for the members not fetched below | LNHB data are published for free use with citation; NNDC/ENSDF are US-government data, public domain |
| Gamma energies and intensities | same; checked against the existing `IsotopeLibrary` values (NNDC NuDat 3 / DDEP) | same |
| Decay chains (members, branching) | standard 4n, 4n+2, 4n+3 series as in ENSDF / IAEA LiveChart | facts, no copyright |
| Source and equilibrium wording | written for FieldTick from general references (UNSCEAR, IAEA safety reports); no text copied | project licence |

Values fetched and compared against the LNHB PDFs during development (2026-12): Cs-134 T1/2 2.0644 a, gammas 604.72 (97.63 %),
795.86 (85.47 %), 569.33 (15.37 %), 801.95 (8.69 %), 563.25 (8.34 %), 1365.19 (3.02 %); Be-7 T1/2 53.22 d, 477.621 keV
(10.44 %); Pa-234m T1/2 1.159 min, 1001.026 keV (0.847 %), 766.361 keV (0.323 %); Pb-214 26.916 min; Bi-214 19.8 min;
Tl-208 3.058 min (583.187 keV); Ac-228 6.15 h; Ra-226 1600 a. The IAEA LiveChart API answered 402 (payment required) and was not
used. The remaining half-lives are the ENSDF/DDEP recommended values as commonly published and are cross-checked by
`NuclideFactsTest` (chain connectivity by Z and A, positive half-lives, intensity ranges, spot values).

## Adding a nuclide

1. Add its step to the chain in `NuclideCatalog.chains` (or a new `ChainId` with a chain).
2. Add a `NuclideFacts` entry; lines come from `AnalysisLibrary` or `extraLines`.
3. Add the element name (`sp_iso_el_*`), chain strings and any new source / note strings in en, cs and sk, and map them in
   `IsotopeInfoSheet.kt`. `NuclideFactsTest` and `IsotopeInfoTest` fail when something is missing.
