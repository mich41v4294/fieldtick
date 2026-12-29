package app.fieldtick.readme.store

/** A caption in one locale: a short headline (at most two lines at the layout width) and one optional line below. */
internal data class Caption(val headline: String, val sub: String)

/**
 * One Play phone screenshot.
 *
 * @param raw candidate raw capture names (first one that exists wins; `_dark` variants render on the dark scheme)
 * @param optional skipped, with a note, when none of [raw] was rendered (features whose screenshot test does not exist yet)
 * @param enabled false keeps the entry (and its captions, which are still checked) in the list but out of the listing; Play takes at
 *   most eight phone screenshots, so a ninth candidate waits here until the owner picks which shot it replaces
 * @param perLocaleRaw a different raw capture for a locale (the Czech UI shot, where one exists)
 */
internal data class Shot(
    val raw: List<String>,
    val captions: Map<String, Caption>,
    val optional: Boolean = false,
    val enabled: Boolean = true,
    val perLocaleRaw: Map<String, String> = emptyMap(),
)

internal object Listing {
    /** Play locale directories, in fastlane naming. The key is also the caption language. */
    val locales = listOf("en-US", "cs-CZ", "sk")

    /** Feature graphic tagline per locale (wraps to two lines at most). */
    val tagline = mapOf(
        "en-US" to "Radiation prospecting together. {detector_models#detector model|detector models} supported.",
        "cs-CZ" to "Prospekce záření společně. Podporujeme {detector_models#model detektoru|modely detektorů|modelů detektorů}.",
        "sk" to "Prospekcia žiarenia spoločne. Podporujeme {detector_models#model detektora|modely detektorov|modelov detektorov}.",
    )

    private fun c(h: String, s: String) = Caption(h, s)

    /**
     * Order is the Play order (1.png ...). Maximum eight; optional shots that are missing are skipped.
     * Rule for captions: the supporting line adds a concrete fact the headline does not state.
     */
    val shots: List<Shot> = listOf(
        Shot(
            raw = listOf("phone_live_calm"),
            captions = mapOf(
                "en-US" to c("See the dose rate at a glance", "Background multiple, significance and trend beside the µSv/h value"),
                "cs-CZ" to c("Dávkový příkon na první pohled", "Násobek pozadí, významnost a trend vedle hodnoty v µSv/h"),
                "sk" to c("Dávkový príkon na prvý pohľad", "Násobok pozadia, významnosť a trend vedľa hodnoty v µSv/h"),
            ),
        ),
        // PLACEHOLDER for GROUP MODE. Skipped until a `*ReadmeShots` test renders `phone_group` (or `phone_group_dark`);
        // add the shot to the group-mode UI module's ReadmeShots class and list its module in
        // tools/readme-composer/build.gradle.kts (readmeShotModules). It then appears here as image 2 with no other change.
        Shot(
            raw = listOf("phone_group", "phone_group_dark"),
            optional = true,
            captions = mapOf(
                "en-US" to c("Prospect together, even without signal", "Friends' positions, tracks and finds on your map, end-to-end encrypted, no server"),
                "cs-CZ" to c("Prospektujte společně i bez signálu", "Polohy, trasy a nálezy přátel na vaší mapě, šifrované end-to-end, bez serveru"),
                "sk" to c("Prospekcia spoločne aj bez signálu", "Polohy, trasy a nálezy priateľov na vašej mape, šifrované end-to-end, bez servera"),
            ),
        ),
        Shot(
            raw = listOf("phone_detector_details_dark"),
            captions = mapOf(
                "en-US" to c("{detector_models#detector model|detector models} supported", "From {detector_families} families, such as RadiaCode, Raysid, GQ GMC, Rad Pro and KC761"),
                "cs-CZ" to c("Podporujeme {detector_models#model detektoru|modely detektorů|modelů detektorů}", "Z {detector_families#rodiny|rodin|rodin}, například RadiaCode, Raysid, GQ GMC, Rad Pro a KC761"),
                "sk" to c("Podporujeme {detector_models#model detektora|modely detektorov|modelov detektorov}", "Z {detector_families#typového radu|typových radov|typových radov}, napríklad RadiaCode, Raysid, GQ GMC, Rad Pro a KC761"),
            ),
        ),
        Shot(
            raw = listOf("phone_map_dark", "phone_map"),
            captions = mapOf(
                "en-US" to c("Map every walk and find", "Offline maps, LiDAR terrain for {lidar_regions#region|regions} and your GPX layers"),
                "cs-CZ" to c("Vaše trasy i nálezy na mapě", "Offline mapy, terén z LiDARu pro {lidar_regions#oblast|oblasti|oblastí} a vaše vrstvy GPX"),
                "sk" to c("Vaše trasy aj nálezy na mape", "Offline mapy, terén z LiDARu pre {lidar_regions#oblasť|oblasti|oblastí} a vaše vrstvy GPX"),
            ),
        ),
        Shot(
            raw = listOf("phone_live_hotspot_dark"),
            captions = mapOf(
                "en-US" to c("Set alarms by level", "Warning and danger levels with sound, voice and watch vibration"),
                "cs-CZ" to c("Alarmy podle úrovní", "Varování a nebezpečí se zvukem, hlasem a vibrací hodinek"),
                "sk" to c("Alarmy podľa úrovní", "Varovanie a nebezpečenstvo so zvukom, hlasom a vibráciou hodiniek"),
            ),
        ),
        Shot(
            raw = listOf("phone_spectrum"),
            captions = mapOf(
                "en-US" to c("Read the gamma spectrum", "Peak detection and U, Th and K line markers"),
                "cs-CZ" to c("Přečtěte si gama spektrum", "Detekce píků a značky čar U, Th a K"),
                "sk" to c("Čítajte gama spektrum", "Detekcia vrcholov a značky čiar U, Th a K"),
            ),
        ),
        // Candidate, DISABLED: the list is already at Play's maximum of eight. To use it, set enabled = true and remove the shot it
        // replaces (suggested: phone_session_detail, "Review every session", which this screen extends with the spectrogram).
        Shot(
            raw = listOf("phone_session_spectrogram"),
            enabled = false,
            captions = mapOf(
                "en-US" to c("See the spectrum along your walk", "Spectrogram, spectrum of any stretch and track colour by U, Th and K"),
                "cs-CZ" to c("Spektrum po celé trase", "Spektrogram, spektrum úseku a barva trasy podle U, Th a K"),
                "sk" to c("Spektrum po celej trase", "Spektrogram, spektrum úseku a farba trasy podľa U, Th a K"),
            ),
        ),
        Shot(
            raw = listOf("phone_finds_dark", "phone_finds"),
            captions = mapOf(
                "en-US" to c("Keep every find with its place", "Photos, notes and a share card that blurs the exact spot"),
                "cs-CZ" to c("Každý nález i s jeho místem", "Fotky, poznámky a karta ke sdílení s rozostřeným místem"),
                "sk" to c("Každý nález aj s jeho miestom", "Fotky, poznámky a karta na zdieľanie s rozmazaným miestom"),
            ),
        ),
        Shot(
            raw = listOf("phone_session_detail"),
            captions = mapOf(
                "en-US" to c("Review every session", "Dose-rate chart, hotspots and the track you walked"),
                "cs-CZ" to c("Projděte si každý záznam", "Graf dávkového příkonu, horká místa a vaše trasa"),
                "sk" to c("Prejdite si každý záznam", "Graf dávkového príkonu, horúce miesta a vaša trasa"),
            ),
        ),
    )

    /** Wear OS raw captures (Robolectric) and emulator captures (watch faces), in Play order. */
    val wearRaw = listOf("watch_live", "watch_actions", "watch_alarm")
    val wearEmulator = listOf("watch_face", "watch_face_digital")
}
