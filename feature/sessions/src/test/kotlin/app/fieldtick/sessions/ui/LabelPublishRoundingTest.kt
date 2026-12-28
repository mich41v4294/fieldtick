package app.fieldtick.sessions.ui

import app.fieldtick.qr.label.LabelContent
import app.fieldtick.sessions.fixtures.FakeData
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LabelPublishRoundingTest {
    private val find = FakeData.findJachymov.copy(uuid = "0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f01", lat = 50.37481, lon = 12.91234)

    private fun label(place: String) = LabelContent(uuid = find.uuid, name = "x", dateText = "", doseText = "", locationText = place)

    @Test fun decliningTheExactLocationRoundsLabelPlacesToTheMinimumBlur() {
        val out = labelsRoundedForPublish(listOf(label("50.37481, 12.91234")), listOf(find)).single()
        assertThat(out.locationText).isNotEmpty()
        assertThat(out.locationText).isNotEqualTo("50.37481, 12.91234")
        assertThat(out.locationText).doesNotContain("50.37481")
    }

    @Test fun labelsWithoutAPlaceAreLeftAlone() {
        val l = label("")
        assertThat(labelsRoundedForPublish(listOf(l), listOf(find)).single()).isEqualTo(l)
    }
}
