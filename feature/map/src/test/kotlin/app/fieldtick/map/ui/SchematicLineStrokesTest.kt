package app.fieldtick.map.ui

import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The schematic renderer's route strokes: the selected route is clearly thicker, every casing is visible. */
class SchematicLineStrokesTest {
    @Test
    fun `selected route is thicker than unselected`() {
        val selCasing = schematicLineStrokes(selected = true).first
        val selLine = schematicLineStrokes(selected = true).second
        val normCasing = schematicLineStrokes(selected = false).first
        val normLine = schematicLineStrokes(selected = false).second
        assertThat(selLine).isGreaterThan(normLine)
        assertThat(selCasing).isGreaterThan(normCasing)
    }

    @Test
    fun `casing is always wider than the colour line so the outline stays visible`() {
        for (selected in listOf(true, false)) {
            val (casing, line) = schematicLineStrokes(selected)
            assertThat(casing).isGreaterThan(line)
            assertThat(casing.value).isGreaterThan(0f)
            assertThat(line.value).isGreaterThan(0f)
        }
    }

    @Test
    fun `widths match the documented dp values`() {
        assertThat(schematicLineStrokes(selected = true)).isEqualTo(15.dp to 10.dp)
        assertThat(schematicLineStrokes(selected = false)).isEqualTo(7.dp to 4.dp)
    }
}
