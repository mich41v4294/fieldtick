package app.fieldtick.live

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtTone
import app.fieldtick.designsystem.ftCpsCompareNote
import app.fieldtick.model.HeroValue

/**
 * Whether the "cps is not comparable between detectors" note shows after the main value changed from [previous]
 * to [current]. Switching to cps shows it again (once per switch); leaving cps clears it; otherwise it keeps
 * [visible] (so a dismissal sticks until the next switch).
 */
internal fun cpsNoteAfter(previous: HeroValue, current: HeroValue, visible: Boolean): Boolean = when {
    current != HeroValue.CPS -> false
    previous != HeroValue.CPS -> true
    else -> visible
}

/** One-time dismissible info banner on Live when counts per second becomes the main value. */
@Composable
internal fun CpsCompareBanner(hero: HeroValue, modifier: Modifier = Modifier) {
    var seen by rememberSaveable { mutableStateOf(hero.name) }
    var visible by rememberSaveable { mutableStateOf(false) }
    val current = hero.name
    if (seen != current) {
        visible = cpsNoteAfter(HeroValue.valueOf(seen), hero, visible)
        seen = current
    }
    if (visible) {
        FtBanner(
            message = ftCpsCompareNote(),
            modifier = modifier,
            tone = FtTone.Neutral,
            onDismiss = { visible = false },
        )
    }
}
