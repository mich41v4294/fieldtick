# Changelog

## [0.3.0](https://github.com/mich41v4294/fieldtick/compare/v0.2.0...v0.3.0) (2027-01-02)


### Features

* **community:** German BfS dose-rate stations layer ([#117](https://github.com/mich41v4294/fieldtick/issues/117)) ([474bc42](https://github.com/mich41v4294/fieldtick/commit/474bc42c8267458546f0216a483a9698c87c6c0c))
* **doselog:** compare the dose with everyday radiation sources ([#71](https://github.com/mich41v4294/fieldtick/issues/71)) ([59a0bf0](https://github.com/mich41v4294/fieldtick/commit/59a0bf0dff05e94aafcda71b26ddbe2774a9d3cb))
* **export:** Safecast-ready bGeigie .LOG export of a recorded session ([#93](https://github.com/mich41v4294/fieldtick/issues/93)) ([0da201f](https://github.com/mich41v4294/fieldtick/commit/0da201faa2e8f0f5cb429276219e2c82337683ad))
* **map:** ČÚZK cadastral parcels and contour lines overlays on one shared WMS overlay source ([#118](https://github.com/mich41v4294/fieldtick/issues/118)) ([33eee70](https://github.com/mich41v4294/fieldtick/commit/33eee70d240c962f907583248edf1cf90b3e54c6))
* **map:** historic imagery without white no-data or black collars, covered years only, periods when zoomed out ([#122](https://github.com/mich41v4294/fieldtick/issues/122)) ([c3de7e3](https://github.com/mich41v4294/fieldtick/commit/c3de7e38eb05859b73eed38c942204275f8230cf))
* **map:** historic orthophoto timeline with current roads on top ([#114](https://github.com/mich41v4294/fieldtick/issues/114)) ([dbabc7d](https://github.com/mich41v4294/fieldtick/commit/dbabc7d89610c36c33ef93c883ab945385960ae5))
* **map:** II./III. military survey and 1950s orthophoto on the historic timeline ([#116](https://github.com/mich41v4294/fieldtick/issues/116)) ([3d91137](https://github.com/mich41v4294/fieldtick/commit/3d9113786749d9bc27aa0c3eba2316e285fafe91))
* **map:** map styles and layers by purpose ([#119](https://github.com/mich41v4294/fieldtick/issues/119)) ([d369151](https://github.com/mich41v4294/fieldtick/commit/d369151893fd8c83cd72bf1e63b63989541d7076))
* **map:** Prospecting style no longer switches on geology and relief ([#121](https://github.com/mich41v4294/fieldtick/issues/121)) ([b089ddc](https://github.com/mich41v4294/fieldtick/commit/b089ddce65bda5e0d815f9c0653f6f47a818e5f4))
* **map:** protected areas and Natura 2000 overlay ([#113](https://github.com/mich41v4294/fieldtick/issues/113)) ([eabbc5c](https://github.com/mich41v4294/fieldtick/commit/eabbc5c46177b51b32ec7831cc5565f91177dcec))
* **spectrum:** offline nuclide and decay-chain facts when tapping a line ([#94](https://github.com/mich41v4294/fieldtick/issues/94)) ([0c26e81](https://github.com/mich41v4294/fieldtick/commit/0c26e81e11287693694b8f4edf52e338ef623b8d))
* **watchface:** five Material 3 Expressive faces bundled in the watch app ([#110](https://github.com/mich41v4294/fieldtick/issues/110)) ([14c44af](https://github.com/mich41v4294/fieldtick/commit/14c44afb5f330b92b5b28004ed24883b6b2eb1c3))


### Bug fixes

* **app:** guard the preferences warm-up so a torn-down test env cannot leak an exception ([#63](https://github.com/mich41v4294/fieldtick/issues/63)) ([147eb8f](https://github.com/mich41v4294/fieldtick/commit/147eb8fc49063e3f4c0b9d008cfb9f4cb4a6dfc3))
* **ble:** a stop or switch no longer waits for the radio link to drop ([#98](https://github.com/mich41v4294/fieldtick/issues/98)) ([cc3a969](https://github.com/mich41v4294/fieldtick/commit/cc3a9691936e6502ce9c7e012c95bc1279daf585))
* **ble:** log the Bluetooth context around a detector stall (other links by type, audio playing) ([#101](https://github.com/mich41v4294/fieldtick/issues/101)) ([41fae01](https://github.com/mich41v4294/fieldtick/commit/41fae01187c273ec8178d9477ab426b0c837de80))
* **ble:** wait for the radio link to drop before reconnecting a stalled RadiaCode ([#62](https://github.com/mich41v4294/fieldtick/issues/62)) ([7f33de2](https://github.com/mich41v4294/fieldtick/commit/7f33de2b68f0dadfb0ccf02cbda16f2376b1cbd5))
* bugs from the first emulator QA pass ([#96](https://github.com/mich41v4294/fieldtick/issues/96)) ([a88cf6d](https://github.com/mich41v4294/fieldtick/commit/a88cf6d1dc715274eb4636054d3e38c735b71d59))
* **car:** car mode mute silences everything, like the phone mute ([#21](https://github.com/mich41v4294/fieldtick/issues/21)) ([497bed1](https://github.com/mich41v4294/fieldtick/commit/497bed1fb882731f2ae0aec9bace39e2e50f1864))
* **community:** show the real names of community points in area details, Near me and search ([#43](https://github.com/mich41v4294/fieldtick/issues/43)) ([1d337ff](https://github.com/mich41v4294/fieldtick/commit/1d337ff1aab7472a38303fbda03ce4378b01c01c))
* **designsystem:** every component in the gallery; coverage test enforces it ([#103](https://github.com/mich41v4294/fieldtick/issues/103)) ([4bf3421](https://github.com/mich41v4294/fieldtick/commit/4bf34217c33751c2f6ff9a7fecc98e0942d50754))
* **designsystem:** every dialog and sheet on the shared components; map panels pull down to close ([#73](https://github.com/mich41v4294/fieldtick/issues/73)) ([8339ad0](https://github.com/mich41v4294/fieldtick/commit/8339ad0c6e0dc9fdb08dbfd3dda70e868b0c1e27))
* **designsystem:** foundation tokens and helpers; the Text button kind renders a text button ([#40](https://github.com/mich41v4294/fieldtick/issues/40)) ([92e4b40](https://github.com/mich41v4294/fieldtick/commit/92e4b4020a40af1f7166e2687ad91061f43edd12))
* **designsystem:** scaffold bar behaviours, footer and max width; one back button ([#65](https://github.com/mich41v4294/fieldtick/issues/65)) ([8d18464](https://github.com/mich41v4294/fieldtick/commit/8d18464e01c9d2fd40c274a961aca5ef3271b272))
* **designsystem:** settings rows and every remaining screen on the shared scaffold ([#85](https://github.com/mich41v4294/fieldtick/issues/85)) ([2106666](https://github.com/mich41v4294/fieldtick/commit/21066667748fffe70194b4486cf2165673e5d9e7))
* **designsystem:** shared cards and empty, error and loading states on non-map screens ([#60](https://github.com/mich41v4294/fieldtick/issues/60)) ([aee2faf](https://github.com/mich41v4294/fieldtick/commit/aee2faf498a761e9b1724ebd83e4ef645fa6a9f3))
* **designsystem:** shared dialog, modal sheet and one map detail sheet for every map window ([#53](https://github.com/mich41v4294/fieldtick/issues/53)) ([93413dd](https://github.com/mich41v4294/fieldtick/commit/93413dddc7a7fcb5ebd4870e4569bc476289b71a))
* **designsystem:** shared text fields, selection controls, menus, tabs, buttons and haptics ([#75](https://github.com/mich41v4294/fieldtick/issues/75)) ([c5ac216](https://github.com/mich41v4294/fieldtick/commit/c5ac216d68f5ada52dea9bc1417a6fee708cc0a1))
* **export:** dose-band colours in KML and GeoJSON for Google Earth and web maps; GPX stays one track ([#86](https://github.com/mich41v4294/fieldtick/issues/86)) ([a06548a](https://github.com/mich41v4294/fieldtick/commit/a06548aa0a7eb6fcb4743fee52551bb45cb01af9))
* **group:** LAN transport stop no longer throws when a link closes concurrently ([#59](https://github.com/mich41v4294/fieldtick/issues/59)) ([920183c](https://github.com/mich41v4294/fieldtick/commit/920183cd3cabf58f1c9a8986b6ce07574d310f6a))
* **group:** link manager no longer swallows cancellation; teardown always closes transports ([#69](https://github.com/mich41v4294/fieldtick/issues/69)) ([5ff6510](https://github.com/mich41v4294/fieldtick/commit/5ff6510076e5d00fe0773086b99617332ceaedcb))
* **live:** show the dose-rate uncertainty with the dose rate; value display setting ([#47](https://github.com/mich41v4294/fieldtick/issues/47)) ([980a774](https://github.com/mich41v4294/fieldtick/commit/980a77480b246635e944a69a0f67b345b2f138c2))
* **location:** filter GPS jitter so a stationary receiver adds no distance ([#57](https://github.com/mich41v4294/fieldtick/issues/57)) ([4e5e369](https://github.com/mich41v4294/fieldtick/commit/4e5e3691cf1a478ce3c29d4ca70333152fcdac4a))
* **map:** align the legend pill with the Near me button ([#30](https://github.com/mich41v4294/fieldtick/issues/30)) ([c415c26](https://github.com/mich41v4294/fieldtick/commit/c415c2626a2fbfbbe6375837554ca21e4ef72d8f))
* **map:** grey out the sweep line direction when the planned style ignores it ([#45](https://github.com/mich41v4294/fieldtick/issues/45)) ([2de9c9e](https://github.com/mich41v4294/fieldtick/commit/2de9c9eebdb0a00989d37492717cb75f70c5602e))
* **map:** keep the area panel height stable so the first Plan a sweep tap lands ([#58](https://github.com/mich41v4294/fieldtick/issues/58)) ([d01c3a9](https://github.com/mich41v4294/fieldtick/commit/d01c3a98c14044fcda150cb183c8a01f4f7a13dd))
* **map:** keep the LiDAR switch aligned with the other layer switches ([#33](https://github.com/mich41v4294/fieldtick/issues/33)) ([7af4cad](https://github.com/mich41v4294/fieldtick/commit/7af4cad5618d110f3903e32594b92be72b851d19))
* **map:** legend pill shares the centre line of the Near me button ([#120](https://github.com/mich41v4294/fieldtick/issues/120)) ([2af3651](https://github.com/mich41v4294/fieldtick/commit/2af36518368ced6323075b4ef7407b6166c4c7d3))
* **map:** legend pill takes the measured bottom edge of the Near me / locate row ([#123](https://github.com/mich41v4294/fieldtick/issues/123)) ([fd6950d](https://github.com/mich41v4294/fieldtick/commit/fd6950dae29b6c5244a0bbdc70eeed8396924ed7))
* **map:** LiDAR masks follow the real country borders (OpenStreetMap, ODbL) ([b7f8b66](https://github.com/mich41v4294/fieldtick/commit/b7f8b66bd5fea8f6cee214ddf85aa068bfeedfc1))
* **map:** LiDAR tiles masked out entirely no longer show as blue squares ([#36](https://github.com/mich41v4294/fieldtick/issues/36)) ([275744e](https://github.com/mich41v4294/fieldtick/commit/275744eede9125d9aec7ecbac7437595757d2a4d))
* **map:** report and licences links in the base map sheet as small icons ([#115](https://github.com/mich41v4294/fieldtick/issues/115)) ([e570556](https://github.com/mich41v4294/fieldtick/commit/e570556059494101860495b921bc8b597a971908))
* **map:** simplify very large sweep areas on save and repair oversized stored ones ([#61](https://github.com/mich41v4294/fieldtick/issues/61)) ([5fffc69](https://github.com/mich41v4294/fieldtick/commit/5fffc697dd4cfbb473cf3e582c1bb8bf9a9035cd))
* **map:** Slovak LiDAR hillshade without transparent holes ([#52](https://github.com/mich41v4294/fieldtick/issues/52)) ([386c146](https://github.com/mich41v4294/fieldtick/commit/386c1469a49be507a55e681e7709623a8be4fa26))
* **map:** switching the geology layer off removes it at once ([#24](https://github.com/mich41v4294/fieldtick/issues/24)) ([96b37d6](https://github.com/mich41v4294/fieldtick/commit/96b37d66b2847e44a8d57acf0e48790d40696fc5))
* one shared UnitFormat for distances, file sizes and durations ([#37](https://github.com/mich41v4294/fieldtick/issues/37)) ([00cb100](https://github.com/mich41v4294/fieldtick/commit/00cb10026fa0b2f92668c1bb200ff695c4f606e8))
* **records:** average the dose line in the elevation profile like the dose-rate chart ([#29](https://github.com/mich41v4294/fieldtick/issues/29)) ([a475759](https://github.com/mich41v4294/fieldtick/commit/a47575963c5103f1d146eab14c9aa142144ec1b6))
* **records:** smooth map follow during session playback ([#32](https://github.com/mich41v4294/fieldtick/issues/32)) ([61164c9](https://github.com/mich41v4294/fieldtick/commit/61164c97fa07f6356e0c297eacaaf2eeb0b6384b))
* **records:** space the Share start / Share end buttons from the session map ([#26](https://github.com/mich41v4294/fieldtick/issues/26)) ([e1eb17b](https://github.com/mich41v4294/fieldtick/commit/e1eb17b453ee429c8efada082520104c8f74308e))
* **records:** the trim preview map shows the whole trip ([#27](https://github.com/mich41v4294/fieldtick/issues/27)) ([f808cad](https://github.com/mich41v4294/fieldtick/commit/f808cad197077e1893f76ff100d2b870ddd74b29))
* release audit (antimeridian distance in group mode, NaN bearing, unused imports, duplicate wrappers) ([#111](https://github.com/mich41v4294/fieldtick/issues/111)) ([6d9da1f](https://github.com/mich41v4294/fieldtick/commit/6d9da1f7fdd537dbaf690d0cecfff644c46adc1f))
* **ui:** findings from emulator verification ([#112](https://github.com/mich41v4294/fieldtick/issues/112)) ([94194e2](https://github.com/mich41v4294/fieldtick/commit/94194e2f36407e354cfee6a073e3658887b4180c))
* **ui:** layout and localisation fixes from the second visual review ([#100](https://github.com/mich41v4294/fieldtick/issues/100)) ([834c020](https://github.com/mich41v4294/fieldtick/commit/834c020ce72cde56f71e9ae9100057ccecdc2121))
* **ui:** layout fixes from the first visual review ([#97](https://github.com/mich41v4294/fieldtick/issues/97)) ([553b66d](https://github.com/mich41v4294/fieldtick/commit/553b66da5a08467392d008a9bf73ca60531aec8a))
* **ui:** one radiation level palette with readable contrast in light, dark and on black ([#44](https://github.com/mich41v4294/fieldtick/issues/44)) ([f95bf08](https://github.com/mich41v4294/fieldtick/commit/f95bf082427f53471ad24d90f578bfb47923faa5))
* **ui:** wear, calibration, unit wrapping and locale fixes from the visual reviews ([#102](https://github.com/mich41v4294/fieldtick/issues/102)) ([480f8dc](https://github.com/mich41v4294/fieldtick/commit/480f8dc8df54a514c93b9a4cbf4fd1ebd4e91f35))
* **ui:** window background follows the app theme; dark widget preview; themed screenshot harnesses ([#99](https://github.com/mich41v4294/fieldtick/issues/99)) ([b6b638a](https://github.com/mich41v4294/fieldtick/commit/b6b638a47f76498261fb9805f800211a43298c5b))
* **watch:** the screen-on refresh of the watch surfaces also works on Wear OS 3 ([#105](https://github.com/mich41v4294/fieldtick/issues/105)) ([a29c8ef](https://github.com/mich41v4294/fieldtick/commit/a29c8ef7c0456030b74bfef2cf77fce15a89f326))
* **wear:** one palette for watch, tile, faces, widget, car and notifications; shared wear components ([#83](https://github.com/mich41v4294/fieldtick/issues/83)) ([954964f](https://github.com/mich41v4294/fieldtick/commit/954964f3c419695643c8e2bad653fb644682b946))

## [0.2.0](https://github.com/mich41v4294/fieldtick/compare/v0.1.0...v0.2.0) (2026-12-29)


### Features

* **alarms:** switch off or limit detector connection alerts per phone and watch ([8bdf009](https://github.com/mich41v4294/fieldtick/commit/8bdf0090182cad8cfa169fb76d40fd3962c051a8))
* **audio:** sound profiles with a quick picker on Live; mute silences everything ([8bdf009](https://github.com/mich41v4294/fieldtick/commit/8bdf0090182cad8cfa169fb76d40fd3962c051a8))
* field-test round 1 (detector link, RadiaCode backfill, groups over hotspot, watch, spectrum energy) ([#7](https://github.com/mich41v4294/fieldtick/pull/7)) ([06b6995](https://github.com/mich41v4294/fieldtick/commit/06b6995e266374ebbe59c47a805953c8dbf91f01))
* **live:** peak locator and precision finding, on the watch too, with a master switch ([8bdf009](https://github.com/mich41v4294/fieldtick/commit/8bdf0090182cad8cfa169fb76d40fd3962c051a8))
* **map:** geology overlay with tap-to-identify (Macrostrat) ([8bdf009](https://github.com/mich41v4294/fieldtick/commit/8bdf0090182cad8cfa169fb76d40fd3962c051a8))
* **map:** readable details for imported GPX points with a photo gallery ([#5](https://github.com/mich41v4294/fieldtick/pull/5)) ([4d6de21](https://github.com/mich41v4294/fieldtick/commit/4d6de21f9ed126ceb7b2d777e2ded531c7d9fb80))
* picture-in-picture live window; car mode keeps the phone's brightness ([#13](https://github.com/mich41v4294/fieldtick/pull/13)) ([51a2006](https://github.com/mich41v4294/fieldtick/commit/51a2006cbcc910154b3c8a03c07587297b61c185))
* **records:** record spectra along the walk with a spectrogram, stretch sums and .rcspg export ([8bdf009](https://github.com/mich41v4294/fieldtick/commit/8bdf0090182cad8cfa169fb76d40fd3962c051a8))
* **sharing:** trim the start and end of a shared session with a two-handle slider ([8bdf009](https://github.com/mich41v4294/fieldtick/commit/8bdf0090182cad8cfa169fb76d40fd3962c051a8))


### Bug fixes

* **ble:** warn when a detector that uses no pairing is paired in Android; Bluetooth debugging help ([#11](https://github.com/mich41v4294/fieldtick/pull/11)) ([45d52c5](https://github.com/mich41v4294/fieldtick/commit/45d52c5907ff6eac094878244e4ac654ffe30fed))
* **calibration:** keep the wizard's progress through link drops and guard detector writes ([#6](https://github.com/mich41v4294/fieldtick/pull/6)) ([36ad65f](https://github.com/mich41v4294/fieldtick/commit/36ad65fe494ad48512dab9bc2c90a887dae8143d))
* **deps:** raise vulnerable libraries to patched versions (Dependabot alerts) ([#14](https://github.com/mich41v4294/fieldtick/pull/14)) ([f37970a](https://github.com/mich41v4294/fieldtick/commit/f37970a5cf3614916e638a1c4933558facc3760f))
* **i18n:** natural Slovak in the Play listing and captions; vrchol instead of pík ([#18](https://github.com/mich41v4294/fieldtick/pull/18)) ([14b66a8](https://github.com/mich41v4294/fieldtick/commit/14b66a8397294daa424dbf57a4edda07fc901ccc))
* **nav:** a page that closes itself as it opens no longer crashes the app ([#12](https://github.com/mich41v4294/fieldtick/pull/12)) ([e7bedbf](https://github.com/mich41v4294/fieldtick/commit/e7bedbf2b2d99ba4d9c80812ad1fcd712ea8ddd0))
* **settings:** keep notification channel rows readable with long status labels ([#15](https://github.com/mich41v4294/fieldtick/pull/15)) ([33447ff](https://github.com/mich41v4294/fieldtick/commit/33447ff6565ef771f3d3562f01ffc6532f5ed63e))
* **settings:** use the standard speaker icon for Sound and speech ([#9](https://github.com/mich41v4294/fieldtick/pull/9)) ([c5f1307](https://github.com/mich41v4294/fieldtick/commit/c5f1307fd820d5d9ac1d9fc5032bae4a41bb6b2c))

## [0.1.0](https://github.com/mich41v4294/fieldtick/compare/v0.1.0...v0.1.0) (2026-12-28)


### Features

* co-organizers, history sharing, R8, settings search and UI audit fixes ([14757c9](https://github.com/mich41v4294/fieldtick/commit/14757c97d9d6e56a474b787adc79447c6cb2e260))
* quick capture, rock catalogue, playback timeline, alarm haptics, Auto flag ([e19b0b8](https://github.com/mich41v4294/fieldtick/commit/e19b0b8e2355cd1aab67f50d17da8724bea0289c))


### Bug fixes

* final UX rounds, map hang, group send-delay and release polish ([bdc319f](https://github.com/mich41v4294/fieldtick/commit/bdc319fef059a941ef59ac9186e5b47ea08ad01c))
* group re-admission and promoted organizers, concurrency pass 2, smoke suite, car and map fixes ([4cbf4d8](https://github.com/mich41v4294/fieldtick/commit/4cbf4d8d12c90c74d83be420e9c0f7d98e658ebd))
* group verification round 2, UX round fixes and CI repairs ([815f485](https://github.com/mich41v4294/fieldtick/commit/815f485736c1262c3844ad70892459a287a8bf91))
* **map:** publish custom layers whose index finished during the first update ([ced0dbb](https://github.com/mich41v4294/fieldtick/commit/ced0dbb95aa60bdaffa6c461ade62d0664cd9ef2))
