package app.fieldtick

import app.fieldtick.detector.DriverRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which drivers the pickers offer, given the "Experimental detectors" and developer-mode switches. */
class DriverVisibilityTest {
    private val all = DriverRegistry(AppGraph.DRIVERS())

    private fun ids(experimentalDetectors: Boolean, developerMode: Boolean) =
        all.visibleTo(experimentalDetectors, developerMode).drivers.map { it.id }

    @Test fun `experimental detectors on - experimental hardware drivers are offered but simulators are not`() {
        val ids = ids(experimentalDetectors = true, developerMode = false)
        assertThat(ids).containsAtLeast("kc761", "opengamma", "shproto", "radiacode", "scinticore")
        // the experimental simulator is a developer tool, never exposed by the experimental switch
        assertThat(ids).doesNotContain("scinticore-sim")
    }

    @Test fun `experimental detectors off - only stable drivers`() {
        val ids = ids(experimentalDetectors = false, developerMode = false)
        assertThat(ids).containsNoneOf("kc761", "opengamma", "shproto", "scinticore-sim")
        assertThat(ids).containsAtLeast("radiacode", "scinticore", "raysid", "radpro")
        assertThat(all.visibleTo(false, false).drivers.none { it.experimental }).isTrue()
    }

    @Test fun `developer mode unlocks experimental simulators but does not force experimental hardware drivers on`() {
        val devOnly = ids(experimentalDetectors = false, developerMode = true)
        assertThat(devOnly).contains("scinticore-sim")
        assertThat(devOnly).containsNoneOf("kc761", "opengamma", "shproto")
        val both = ids(experimentalDetectors = true, developerMode = true)
        assertThat(both).containsAtLeast("scinticore-sim", "kc761", "opengamma", "shproto")
    }

    @Test fun `stable drivers are visible under every combination`() {
        for (exp in listOf(true, false)) for (dev in listOf(true, false)) {
            assertThat(ids(exp, dev)).containsAtLeast("radiacode", "scinticore", "simulator")
        }
    }

    @Test fun `scinticore is a stable driver and its simulator stays experimental`() {
        assertThat(all.byId("scinticore")!!.experimental).isFalse()
        assertThat(all.byId("scinticore-sim")!!.experimental).isTrue()
    }
}
