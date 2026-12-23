package app.fieldtick.ui.connect

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * "Connect a detector" flow shared by the Live screen's Connect button (and anything else):
 * permissions → remembered detector / scan list / simulator → CompanionDeviceManager offer → start.
 * CONTRACT with the navigation graph: [rememberConnectFlow] + [ConnectFlowHost] + [ConnectFlow.open].
 */
@Stable
class ConnectFlow {
    var visible by mutableStateOf(false)
        internal set

    fun open() { visible = true }
    fun close() { visible = false }
}

@Composable
fun rememberConnectFlow(): ConnectFlow = remember { ConnectFlow() }

/** Renders the flow's sheet/dialogs while [ConnectFlow.visible]. Place once in the shell. */
@Composable
fun ConnectFlowHost(flow: ConnectFlow) {
}
