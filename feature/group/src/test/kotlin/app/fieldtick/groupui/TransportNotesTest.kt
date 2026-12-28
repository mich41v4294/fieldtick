package app.fieldtick.groupui

import app.fieldtick.groupui.model.TransportKind
import app.fieldtick.groupui.model.TransportProblem
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.ui.transportNoteText
import app.fieldtick.groupui.ui.transportSummaryText
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What the sync card says about the transports, e.g. on GrapheneOS without Play services (design 13.3). */
class TransportNotesTest {
    private fun t(nearby: TransportProblem, lan: TransportProblem) =
        listOf(TransportStatusUi(TransportKind.NEARBY, nearby), TransportStatusUi(TransportKind.LAN, lan))

    @Test fun withoutNearbyTheCardSaysItConnectsOverTheLocalNetwork() {
        assertThat(transportSummaryText(t(TransportProblem.NOT_AVAILABLE, TransportProblem.NONE))).isEqualTo(R.string.ft_grp_lan_only_active)
    }

    @Test fun withoutNearbyAndWithoutAUsableLanItSaysWhatToDo() {
        for (lan in listOf(TransportProblem.NO_NETWORK, TransportProblem.NEEDS_PERMISSION, TransportProblem.OFF_IN_SETTINGS, TransportProblem.ISOLATED)) {
            assertThat(transportSummaryText(t(TransportProblem.NOT_AVAILABLE, lan))).isEqualTo(R.string.ft_grp_nearby_missing_short)
        }
    }

    @Test fun nothingWhileNearbyWorks() {
        assertThat(transportSummaryText(t(TransportProblem.NONE, TransportProblem.NONE))).isNull()
        assertThat(transportSummaryText(emptyList())).isNull()
    }

    @Test fun aMissingLocalNetworkPermissionIsExplained() {
        assertThat(transportNoteText(TransportStatusUi(TransportKind.LAN, TransportProblem.NEEDS_PERMISSION))).isEqualTo(R.string.ft_grp_transport_lan_needs_permission)
        assertThat(transportNoteText(TransportStatusUi(TransportKind.NEARBY, TransportProblem.NEEDS_PERMISSION))).isEqualTo(R.string.ft_grp_transport_needs_permission)
    }
}
