# FieldTick terminology: English / Czech / Slovak

Use this glossary for every user-visible text: phone and watch string resources, notifications, Kotlin
phrase tables (TTS in `core/audiologic`) and the docs. `I18nResourcesTest` (in `core/audiologic`) fails
the build on missing translations, placeholder mismatches, missing plural categories and a plain space
between a number and its unit. It does not check wording, so check new strings against this file.

## Style rules

| Rule | Czech | Slovak |
|---|---|---|
| Address the user formally ("vy"), as the Android system UI does. Plural forms are gender-neutral. | *Zapněte detektor* | *Zapnite detektor* |
| Buttons and menu items: infinitive. Instructions in body text: imperative. | *Nastavit pozadí*; *Držte detektor…* | *Nastaviť pozadie*; *Držte detektor…* |
| Avoid gendered past tense about the user ("Ověřil(a) jsem"). Use a passive or neutral form. | *Ověřeno: …*, *Autor měření: …* | *Overené: …*, *Autor merania: …* |
| Decimal comma. Code formats numbers with the locale; strings never hard-code "0.25". | 0,25 µSv/h | 0,25 µSv/h |
| A no-break space (`\u00A0` in XML) goes between a number or placeholder and its unit or %. The test enforces this. | 0,12\u00A0µSv/h, 20\u00A0%, 3\u00A0min | same |
| Write "×" directly before the number, with no space. | ×3 pozadí | ×3 pozadia |
| Dates. | d. M. yyyy H:mm | d. M. yyyy H:mm |
| Quotation marks. | „…“ | „…“ |
| Brand names stay as they are: FieldTick, RadiaCode, Raysid, Atom, KC761, MultiGeiger, bGeigie, Safecast, uRADMonitor, RHVoice, Galaxy Wearable. "FieldTick" is declined like a masculine noun. | ve FieldTicku, z FieldTicku | vo FieldTicku, z FieldTicku |
| Žhavá místa is a Czech proper name. Czech declines it in running text. Slovak keeps it unchanged and uses an apposition ("web Žhavá místa"). | na Žhavých místech | na webe Žhavá místa |
| Slovak is not Czech with the diacritics swapped. Watch for bohemisms (e.g. *balíček* → *balík*, *Oznámenia* → *Upozornenia*, *zmazať* → *odstrániť*). | | |

## Radiation and measurement

| English | Czech | Slovak | Notes |
|---|---|---|---|
| dose rate | dávkový příkon | dávkový príkon | Slovak also has "príkon dávky". We use one term: dávkový príkon (the term in SK monitoring practice, and parallel to Czech). |
| dose | dávka | dávka | |
| cumulative / accumulated dose (detector total) | nasbíraná dávka | nazbieraná dávka | |
| session dose (dose since the survey started) | dávka za měření | dávka za meranie | It resets when the survey starts, not when recording starts. See "survey" below. |
| count rate | četnost (impulzů) | početnosť (impulzov) | |
| counts | impulzy | impulzy | |
| cps (unit) | cps | cps | We keep "cps", not "imp/s": the detectors, the vendor app and the community (Žhavá místa, Safecast) all print cps, and the unit labels are shared with code formatters (`translatable="false"`). In speech: *impulzů za sekundu* / *impulzov za sekundu*. |
| µSv/h (spoken) | mikrosievert za hodinu (1), mikrosieverty (2–4), mikrosievertů (0, 5+), mikrosievertu (decimals) | mikrosievert, mikrosieverty, mikrosievertov, mikrosievertu | Decimals take the genitive singular: *0,25 mikrosievertu*. |
| background | pozadí | pozadie | |
| × background | × pozadí | × pozadia (with a number: ×3 pozadia) | |
| times background (spoken) | {n} krát pozadí | {n} krát pozadie | |
| σ / sigma (significance) | σ, význ. | σ, význ. | |
| net / gross | netto (prose: čistý) / brutto | netto / brutto | |
| live time / dead time | živá doba / mrtvá doba | živý čas / mŕtvy čas | |
| spectrum / spectra | spektrum / spektra | spektrum / spektrá | |
| spectral line | čára | čiara | Not "linie". |
| peak (highest value; spectrum peak / photopeak; peak search) | špička / maximum (value), pík (spectrum) | vrchol (vrcholy, vrcholu; "Vrchol µSv/h", "Vynulovať vrchol", "vrcholová hodnota") | Slovak: user decision, one term for every meaning. Not "špička", "maximum" or "pík". |
| isotope hint | odhad izotopů | odhad izotopov | |
| uranium / thorium series | uranová / thoriová řada | uránový / tóriový rad | |
| detector | detektor | detektor | |
| firmware | firmware | firmvér | |

## Alarms

| English | Czech | Slovak | Notes |
|---|---|---|---|
| alarm | alarm | alarm | "Poplach" only in *falešný poplach* / *falošný poplach* (false alarm). |
| Notice / Warning / High alarm | Upozornění / Varování / Vysoký alarm | Upozornenie / Varovanie / Vysoký alarm | Top level is a threshold label, not a danger or safety statement (Play policy): never "Danger" / "Nebezpečí" / "Nebezpečenstvo". Watch shows just "ALARM". |
| Interesting / Hot (× background levels) | Zajímavé / Horké | Zaujímavé / Horúce | |
| hotspot (statistical, σ) | anomálie | anomália | Not "horké místo": that clashes with the "Hot" level. |
| hottest spot (on a rock) | nejaktivnější místo | najaktívnejšie miesto | Not "nejžhavější"/"najžiarivejší" ("žiarivý" means shining). |
| acknowledge | Potvrdit | Potvrdiť | |
| back to normal | opět v normě | opäť v norme | Not "v normálu" (colloquial). |
| connection watchdog | hlídání spojení | stráženie spojenia | |
| watch guard | hlídání na hodinkách | stráženie na hodinkách | |

## Workflow

| English | Czech | Slovak | Notes |
|---|---|---|---|
| survey (connected live monitoring, from Connect to Stop) | měření | meranie | Also the watch's "Session", which is the phone's survey: *Neměří se*, *Měření ukončeno*. |
| session (a recording kept in Records) | záznam | záznam | *Spustit záznam*, *Záznamy*, *Dávka záznamu*. |
| recording (state) / Record | nahrávání / Nahrávat | nahrávanie / Nahrávať | |
| walk (default session name) | vycházka | vychádzka | |
| find / Mark find | nález / Označit nález | nález / Označiť nález | |
| rock measurement | měření kamene | meranie kameňa | We use "kámen" (a piece you hold) rather than "hornina" (a rock type, i.e. the material). |
| standard rock measurement | standardní měření kamene | štandardné meranie kameňa | |
| hand specimen / outcrop | vzorek do ruky / výchoz | vzorka do ruky / výchoz | |
| sensor mark | značka senzoru | značka senzora | |
| detector housing | kryt detektoru | kryt detektora | "pouzdro" / "puzdro" is the protective case. |
| Set background / background capture | Nastavit pozadí / měření pozadí | Nastaviť pozadie / meranie pozadia | |
| Announce (reading) / announcement | Ohlásit (hodnotu) / hlášení | Ohlásiť / hlásenie | |
| Mute | Ztlumit | Stlmiť | |
| Locator beep / Find detector | Zapípat detektorem / Najít detektor | Zapípať detektorom / Nájsť detektor | |
| ticks (audio) | cvakání | cvakanie | |
| Live (tab) | Živě | Naživo | |
| Finds / Map / Spectrum / Settings (tabs) | Nálezy / Mapa / Spektrum / Nastavení | Nálezy / Mapa / Spektrum / Nastavenia | |
| heat map / heat grid | tepelná mapa / tepelná mřížka | tepelná mapa / tepelná mriežka | Not "teplotní" (that means temperature). |
| offline maps / offline area | offline mapy / offline oblast | offline mapy / offline oblasť | |
| satellite imagery | satelitní snímky | satelitné snímky | |
| terrain relief / hillshade | stínovaný reliéf | tieňovaný reliéf | |
| Terrain & LIDAR | Terén a LIDAR | Terén a LIDAR | Hungary's contour-derived 25 m DEM derivative is credited as Terrain, not LIDAR; PL and DE products are LIDAR-derived. |
| tourist map | turistická mapa | turistická mapa | |
| Map style (Map tab: a preset of background and layers) | Styl mapy | Štýl mapy | Presets: Terénní práce / Prospekce / Historie / Terén / Záření (sk: Terénna práca / Prospekcia / História / Terén / Žiarenie). User action: Uložit / Uložiť, Obnovit / Obnoviť styl. |
| Advanced: all layers (Map tab: layers by purpose) | Pokročilé: všechny vrstvy | Pokročilé: všetky vrstvy | Groups: Terén, Geologie a radiace, Příroda a pozemky, Komunita, Moje data. |
| Background (Map tab: Topo, Standard, Satellite, Tourist, Historic) | Podklad | Podklad | Tiles: Topografická / Standardní / Satelitní / Turistická (sk: Topografická / Štandardná / Satelitná / Turistická). |
| quick switches (chips under the Map top bar) | rychlé přepínače | rýchle prepínače | |
| legend (Map tab) | legenda | legenda | |
| layer loading / ready | načítání / připraveno | načítavanie / pripravené | |
| layer unavailable / no data | není k dispozici / žádná data | nie je k dispozícii / žiadne dáta | |
| share / shareable / private | sdílet / sdílitelné / soukromé | zdieľať / zdieľateľné / súkromné | |
| blur (coordinates) | rozmazat | rozmazať | |

## System and settings

| English | Czech | Slovak | Notes |
|---|---|---|---|
| notifications | oznámení | upozornenia | These are the Android system terms. |
| Nearby devices (permission) | Zařízení v okolí | Zariadenia v okolí | |
| tap | klepnout | ťuknúť | |
| delete / clear (log, search) | smazat / vymazat | odstrániť / vymazať | |
| backup / restore | záloha / obnovení | záloha / obnovenie | |
| Google Drive | Disk Google | Disk Google | This is the localized product name. |
| bug report ZIP | ZIP pro hlášení chyby | ZIP pre hlásenie chyby | |
| buffer | buffer (buffery) | buffer (buffery) | |
| speech engine / voice | hlasový modul / hlas | hlasový modul / hlas | |
| watch app | aplikace pro hodinky | aplikácia pre hodinky | |
| Experimental (badge) / Experimental detectors (setting) | Experimentální / Experimentální detektory | Experimentálny / Experimentálne detektory | Settings › Diagnostics › Detectors. Developer mode (simulators, debug tools) is a separate switch. |
| custom map layer (imported GPX) | vlastní vrstvy mapy (Vlastní vrstvy mapy) | vlastné vrstvy mapy (Vlastné vrstvy mapy) | |
| Install on watch (watch app from the phone) | Instalace FieldTicku do hodinek | Inštalácia FieldTicku do hodiniek | Sideload builds only. |
| group (friends who share positions and finds) | skupina | skupina | Group mode. Always "skupina", never "tým" or "parta". |
| outing (a shared survey of a group) | vycházka | vychádzka | Same word as the default session name "walk". |
| member (of a group) | člen | člen | Plural: členové / členovia; "o členech" / "o členoch". |
| organizer (member who created the group) | organizátor | organizátor | Not "admin". Only the organizer can remove members or dissolve the group. |
