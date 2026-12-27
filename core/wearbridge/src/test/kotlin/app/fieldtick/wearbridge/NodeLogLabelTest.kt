package app.fieldtick.wearbridge

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NodeLogLabelTest {
    private val id = "a1b2c3d4e5f6"
    private val name = "Wear OS watch (9F2C)"

    @Test fun `release shows a short id and no display name`() {
        val label = NodeLogLabel.of(id, name, debuggable = false)
        assertThat(label).isEqualTo("node a1b2…")
        assertThat(label).doesNotContain("Wear OS watch")
        assertThat(label).doesNotContain("9F2C")
        assertThat(label).doesNotContain("c3d4")
    }

    @Test fun `debuggable builds show name and id`() {
        assertThat(NodeLogLabel.of(id, name, debuggable = true)).isEqualTo("$name ($id)")
    }

    @Test fun `missing values do not crash`() {
        assertThat(NodeLogLabel.of(null, null, debuggable = false)).isEqualTo("node ?…")
        assertThat(NodeLogLabel.of(null, null, debuggable = true)).isEqualTo("? (?)")
    }
}
