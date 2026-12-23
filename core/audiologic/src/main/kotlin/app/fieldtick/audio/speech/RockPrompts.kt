package app.fieldtick.audio.speech

/**
 * Spoken step prompts of the standard rock measurement ("FieldTick Rock Protocol v1"), so the protocol can be
 * followed hands-free with earbuds or the phone/watch speaker. Kept apart from [PhraseTable] (plain sentences,
 * no inflection needed).
 */
enum class RockPrompt {
    /** Wizard opened: preparation reminder. */
    PREPARE,

    /** Background capture started. */
    BACKGROUND_START,

    /** Background capture finished. */
    BACKGROUND_DONE,

    /** Search the specimen for its hottest spot. */
    SEARCH,

    /** Place the marked crystal position on the hottest spot. */
    PLACE,

    /** Counting started. */
    COUNTING,

    /** Counting finished, result is ready. */
    DONE,

    /** Re-position for a repeat measurement. */
    REPEAT,
}

object RockPrompts {
    fun text(prompt: RockPrompt, lang: SpeechLanguage): String = when (lang) {
        SpeechLanguage.EN -> EN.getValue(prompt)
        SpeechLanguage.CS -> CS.getValue(prompt)
        SpeechLanguage.SK -> SK.getValue(prompt)
    }

    private val EN = mapOf(
        RockPrompt.PREPARE to "Standard rock measurement. Take the detector out of its case and put the rock in a bag.",
        RockPrompt.BACKGROUND_START to "Measuring background for one minute. Keep the detector away from rocks.",
        RockPrompt.BACKGROUND_DONE to "Background done.",
        RockPrompt.SEARCH to "Find the hottest spot of the rock. Follow the ticks.",
        RockPrompt.PLACE to "Put the marked spot of the detector on the hottest spot and keep still.",
        RockPrompt.COUNTING to "Counting for three minutes. Do not move.",
        RockPrompt.DONE to "Measurement finished.",
        RockPrompt.REPEAT to "Lift the detector and place it again on the same spot.",
    )

    private val CS = mapOf(
        RockPrompt.PREPARE to "Standardní měření kamene. Vyndejte detektor z pouzdra a dejte kámen do sáčku.",
        RockPrompt.BACKGROUND_START to "Měřím pozadí, jednu minutu. Držte detektor dál od kamenů.",
        RockPrompt.BACKGROUND_DONE to "Pozadí změřeno.",
        RockPrompt.SEARCH to "Najděte nejaktivnější místo kamene. Řiďte se cvakáním.",
        RockPrompt.PLACE to "Přiložte označené místo detektoru na nejaktivnější místo a nehýbejte se.",
        RockPrompt.COUNTING to "Měřím tři minuty. Nehýbejte se.",
        RockPrompt.DONE to "Měření dokončeno.",
        RockPrompt.REPEAT to "Zvedněte detektor a přiložte ho znovu na stejné místo.",
    )

    private val SK = mapOf(
        RockPrompt.PREPARE to "Štandardné meranie kameňa. Vyberte detektor z puzdra a dajte kameň do vrecka.",
        RockPrompt.BACKGROUND_START to "Meriam pozadie, jednu minútu. Držte detektor ďalej od kameňov.",
        RockPrompt.BACKGROUND_DONE to "Pozadie zmerané.",
        RockPrompt.SEARCH to "Nájdite najaktívnejšie miesto kameňa. Riaďte sa cvakaním.",
        RockPrompt.PLACE to "Priložte označené miesto detektora na najaktívnejšie miesto a nehýbte sa.",
        RockPrompt.COUNTING to "Meriam tri minúty. Nehýbte sa.",
        RockPrompt.DONE to "Meranie dokončené.",
        RockPrompt.REPEAT to "Zdvihnite detektor a priložte ho znova na to isté miesto.",
    )
}
