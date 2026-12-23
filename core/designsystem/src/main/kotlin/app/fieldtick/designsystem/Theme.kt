package app.fieldtick.designsystem

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import app.fieldtick.model.AlarmLevel

/** Fixed, semantic radiation-level colours (never taken from the wallpaper). */
object LevelColors {
    val calm = Color(0xFF2E7D5B)
    val notice = Color(0xFFC77700)
    val warning = Color(0xFFD84315)
    val danger = Color(0xFFB71C1C)
    val lost = Color(0xFF6A1B9A)

    fun of(level: AlarmLevel): Color = when (level) {
        AlarmLevel.NONE -> calm
        AlarmLevel.NOTICE -> notice
        AlarmLevel.WARNING -> warning
        AlarmLevel.DANGER -> danger
        AlarmLevel.CONNECTION_LOST -> lost
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FieldTickTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(ctx)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> expressiveLightColorScheme()
    }
    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}
