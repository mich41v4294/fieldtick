package app.fieldtick.ui.adaptive

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import app.fieldtick.ui.nav.Tab
import app.fieldtick.ui.shell.tabForShortcut
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class AdaptiveInfoTest {
    @Test
    fun `width and height classes use the Material 3 breakpoints`() {
        assertThat(listOf(0, 599, 600, 839, 840, 1199, 1200, 2000).map(WidthClass::of)).containsExactly(
            WidthClass.COMPACT, WidthClass.COMPACT, WidthClass.MEDIUM, WidthClass.MEDIUM,
            WidthClass.EXPANDED, WidthClass.EXPANDED, WidthClass.LARGE, WidthClass.LARGE,
        ).inOrder()
        assertThat(listOf(300, 479, 480, 899, 900).map(HeightClass::of)).containsExactly(
            HeightClass.COMPACT, HeightClass.COMPACT, HeightClass.MEDIUM, HeightClass.MEDIUM, HeightClass.EXPANDED,
        ).inOrder()
    }

    @Test
    fun `shell navigation follows the size class and keeps a landscape phone on the narrow rail`() {
        fun nav(w: Int, h: Int) = shellNavigation(AdaptiveInfo(w, h))
        assertThat(nav(411, 891)).isEqualTo(ShellNavigation.BAR)
        assertThat(nav(599, 900)).isEqualTo(ShellNavigation.BAR)
        assertThat(nav(600, 900)).isEqualTo(ShellNavigation.RAIL)
        assertThat(nav(840, 1000)).isEqualTo(ShellNavigation.RAIL)
        assertThat(nav(1200, 900)).isEqualTo(ShellNavigation.WIDE_RAIL)
        assertThat(nav(891, 411)).isEqualTo(ShellNavigation.RAIL)
        assertThat(nav(1280, 400)).isEqualTo(ShellNavigation.RAIL)
    }

    @Test
    fun `list and detail sit side by side from the expanded width`() {
        assertThat(AdaptiveInfo(411, 891).twoPane).isFalse()
        assertThat(AdaptiveInfo(839, 900).twoPane).isFalse()
        assertThat(AdaptiveInfo(840, 900).twoPane).isTrue()
        assertThat(AdaptiveInfo(1280, 800).twoPane).isTrue()
    }

    @Test
    fun `a tabletop foldable does not split into side-by-side panes`() {
        val hinge = Rect(0f, 1000f, 1800f, 1000f)
        val info = AdaptiveInfo(900, 700, Posture.TABLETOP, hinge)
        assertThat(info.isTabletop).isTrue()
        assertThat(info.twoPane).isFalse()
        assertThat(info.sideBySide).isFalse()
        // Posture without hinge bounds is not a usable tabletop.
        assertThat(AdaptiveInfo(900, 700, Posture.TABLETOP, null).isTabletop).isFalse()
    }

    @Test
    fun `live and map sit chart beside content on wide landscape windows only`() {
        assertThat(AdaptiveInfo(411, 891).sideBySide).isFalse()
        assertThat(AdaptiveInfo(891, 411).sideBySide).isTrue()
        assertThat(AdaptiveInfo(1280, 800).sideBySide).isTrue()
        // Portrait tablet: tall, so the content stacks.
        assertThat(AdaptiveInfo(800, 1280).sideBySide).isFalse()
    }

    @Test
    fun `keyboard shortcut digits map to the bar order`() {
        assertThat(listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five).map(::tabForShortcut)).containsExactlyElementsIn(Tab.entries).inOrder()
        assertThat(tabForShortcut(Key.Six)).isNull()
    }
}
