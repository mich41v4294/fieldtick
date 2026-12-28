package app.fieldtick.ui.permissions

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Per-feature permission gate logic with a fake permission state: not asked / granted / denied / permanently denied. */
class PermissionLogicTest {
    private class FakeProbe : PermissionProbe {
        val granted = mutableSetOf<String>()
        val asked = mutableSetOf<String>()
        val rationale = mutableSetOf<String>()
        override fun granted(permission: String) = permission in granted
        override fun asked(permission: String) = permission in asked
        override fun rationaleAllowed(permission: String) = permission in rationale
    }

    private val sdk = 34
    private val bt = listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT")

    @Test fun `group mode asks for the local network permission on Android 17 only`() {
        val nearby36 = PermissionLogic.groupNearby(36)
        assertThat(nearby36).doesNotContain(PermissionLogic.ACCESS_LOCAL_NETWORK)
        assertThat(nearby36).contains("android.permission.NEARBY_WIFI_DEVICES")
        val nearby37 = PermissionLogic.groupNearby(37)
        assertThat(nearby37).containsAtLeastElementsIn(nearby36)
        assertThat(nearby37).contains("android.permission.ACCESS_LOCAL_NETWORK")
        // a phone that granted Nearby devices before the update is asked once more (Android grants it without a second prompt)
        val p = FakeProbe().apply { granted += nearby36; asked += nearby36 }
        assertThat(PermissionLogic.status(JitFeature.NEARBY, 37, p) { PermissionLogic.groupNearby(it) }).isEqualTo(PermissionStatus.NOT_ASKED)
        p.granted += PermissionLogic.ACCESS_LOCAL_NETWORK
        assertThat(PermissionLogic.status(JitFeature.NEARBY, 37, p) { PermissionLogic.groupNearby(it) }).isEqualTo(PermissionStatus.GRANTED)
    }

    @Test fun `nothing asked yet means not asked`() {
        assertThat(PermissionLogic.status(JitFeature.BLUETOOTH, sdk, FakeProbe())).isEqualTo(PermissionStatus.NOT_ASKED)
    }

    @Test fun `all granted is granted`() {
        val p = FakeProbe().apply { granted += bt }
        assertThat(PermissionLogic.status(JitFeature.BLUETOOTH, sdk, p)).isEqualTo(PermissionStatus.GRANTED)
    }

    @Test fun `asked and denied with a rationale can be asked again`() {
        val p = FakeProbe().apply { asked += bt; rationale += bt }
        assertThat(PermissionLogic.status(JitFeature.BLUETOOTH, sdk, p)).isEqualTo(PermissionStatus.DENIED)
    }

    @Test fun `asked and denied without a rationale is permanently denied`() {
        val p = FakeProbe().apply { asked += bt }
        assertThat(PermissionLogic.status(JitFeature.BLUETOOTH, sdk, p)).isEqualTo(PermissionStatus.PERMANENTLY_DENIED)
    }

    @Test fun `location is granted by either precision`() {
        val p = FakeProbe().apply { granted += "android.permission.ACCESS_COARSE_LOCATION" }
        assertThat(PermissionLogic.status(JitFeature.LOCATION, sdk, p)).isEqualTo(PermissionStatus.GRANTED)
    }

    @Test fun `notifications need no permission below Android 13`() {
        assertThat(PermissionLogic.status(JitFeature.NOTIFICATIONS, 32, FakeProbe())).isEqualTo(PermissionStatus.GRANTED)
        assertThat(PermissionLogic.status(JitFeature.NOTIFICATIONS, 33, FakeProbe())).isEqualTo(PermissionStatus.NOT_ASKED)
    }

    @Test fun `plan proceeds when granted, asks otherwise, opens settings when everything is blocked`() {
        val p = FakeProbe().apply { granted += "android.permission.CAMERA" }
        assertThat(PermissionLogic.plan(listOf(JitFeature.CAMERA), sdk, p)).isEqualTo(PermissionLogic.Plan.Proceed)
        assertThat(PermissionLogic.plan(listOf(JitFeature.CAMERA, JitFeature.MICROPHONE), sdk, p))
            .isEqualTo(PermissionLogic.Plan.Ask(listOf(JitFeature.MICROPHONE), emptyList()))
        p.asked += "android.permission.RECORD_AUDIO" // asked, no rationale: permanent
        assertThat(PermissionLogic.plan(listOf(JitFeature.MICROPHONE), sdk, p))
            .isEqualTo(PermissionLogic.Plan.OpenSettings(listOf(JitFeature.MICROPHONE)))
        // A mix: the askable feature is asked, the blocked one is reported.
        assertThat(PermissionLogic.plan(listOf(JitFeature.MICROPHONE, JitFeature.BLUETOOTH), sdk, p))
            .isEqualTo(PermissionLogic.Plan.Ask(listOf(JitFeature.BLUETOOTH), listOf(JitFeature.MICROPHONE)))
    }

    @Test fun `simulator survey start asks for nothing but notifications`() {
        val features = PermissionLogic.surveyFeatures(needsBluetooth = false, simulator = true, startsSurvey = true) { PermissionStatus.NOT_ASKED }
        assertThat(features).containsExactly(JitFeature.NOTIFICATIONS)
        assertThat(features).doesNotContain(JitFeature.BLUETOOTH)
        assertThat(features).doesNotContain(JitFeature.LOCATION)
    }

    @Test fun `simulator survey start with notifications already answered asks for nothing`() {
        val answered = PermissionLogic.surveyFeatures(false, true, true) { PermissionStatus.DENIED }
        assertThat(answered).isEmpty()
    }

    @Test fun `real detector survey start asks bluetooth then offers notifications and location once`() {
        val first = PermissionLogic.surveyFeatures(true, false, true) { PermissionStatus.NOT_ASKED }
        assertThat(first).containsExactly(JitFeature.BLUETOOTH, JitFeature.NOTIFICATIONS, JitFeature.LOCATION).inOrder()
        val later = PermissionLogic.surveyFeatures(true, false, true) { if (it == JitFeature.BLUETOOTH) PermissionStatus.NOT_ASKED else PermissionStatus.DENIED }
        assertThat(later).containsExactly(JitFeature.BLUETOOTH)
    }

    @Test fun `a bluetooth scan or pairing asks only for bluetooth`() {
        assertThat(PermissionLogic.surveyFeatures(true, false, false) { PermissionStatus.NOT_ASKED }).containsExactly(JitFeature.BLUETOOTH)
    }

    // ----- the gate state machine ------------------------------------------------------------------------

    private class FakeUi(val probe: FakeProbe) : PermissionUi {
        var explained: List<JitFeature>? = null
        var explainedBlocked: List<JitFeature>? = null
        var settingsOpened = 0
        var launched: List<String>? = null
        var onContinue: () -> Unit = {}
        var onNotNow: () -> Unit = {}
        var onOpenSettings: () -> Unit = {}
        override fun explain(features: List<JitFeature>, blocked: List<JitFeature>, onContinue: () -> Unit, onNotNow: () -> Unit) {
            explained = features; explainedBlocked = blocked; this.onContinue = onContinue; this.onNotNow = onNotNow
        }
        override fun explainBlocked(features: List<JitFeature>, onOpenSettings: () -> Unit, onNotNow: () -> Unit) {
            explainedBlocked = features; this.onOpenSettings = onOpenSettings; this.onNotNow = onNotNow
        }
        override fun launch(permissions: List<String>) { launched = permissions }
        override fun openSettings() { settingsOpened++ }
        override fun markAsked(permissions: Collection<String>) { probe.asked += permissions }
    }

    private fun gate(p: FakeProbe, ui: FakeUi) = PermissionGate(sdk, p, ui, nearby = { emptyList() })

    @Test fun `a granted feature never shows anything`() {
        val p = FakeProbe().apply { granted += "android.permission.CAMERA" }
        val ui = FakeUi(p)
        var out: PermissionOutcome? = null
        gate(p, ui).ask(listOf(JitFeature.CAMERA)) { out = it }
        assertThat(out!!.allGranted()).isTrue()
        assertThat(ui.explained).isNull()
        assertThat(ui.launched).isNull()
    }

    @Test fun `the system dialog only follows the explanation`() {
        val p = FakeProbe()
        val ui = FakeUi(p)
        var out: PermissionOutcome? = null
        val g = gate(p, ui)
        g.ask(listOf(JitFeature.CAMERA)) { out = it }
        assertThat(ui.explained).containsExactly(JitFeature.CAMERA)
        assertThat(ui.launched).isNull() // nothing asked before the user continues
        assertThat(p.asked).isEmpty()
        ui.onContinue()
        assertThat(ui.launched).containsExactly("android.permission.CAMERA")
        p.granted += "android.permission.CAMERA"
        g.onSystemResult()
        assertThat(out!!.has(JitFeature.CAMERA)).isTrue()
    }

    @Test fun `not now reports a denial without asking and without remembering an ask`() {
        val p = FakeProbe()
        val ui = FakeUi(p)
        var out: PermissionOutcome? = null
        gate(p, ui).ask(listOf(JitFeature.MICROPHONE)) { out = it }
        ui.onNotNow()
        assertThat(out!!.denied).containsExactly(JitFeature.MICROPHONE)
        assertThat(ui.launched).isNull()
        assertThat(p.asked).isEmpty() // so the next request is still "not asked", not "permanently denied"
    }

    @Test fun `denial with the dialog gone is reported as blocked`() {
        val p = FakeProbe()
        val ui = FakeUi(p)
        var out: PermissionOutcome? = null
        val g = gate(p, ui)
        g.ask(listOf(JitFeature.MICROPHONE)) { out = it }
        ui.onContinue()
        g.onSystemResult() // denied, no rationale: "don't ask again"
        assertThat(out!!.blocked).containsExactly(JitFeature.MICROPHONE)
    }

    @Test fun `permanently denied explains and opens the settings only on request`() {
        val p = FakeProbe().apply { asked += "android.permission.RECORD_AUDIO" }
        val ui = FakeUi(p)
        var out: PermissionOutcome? = null
        gate(p, ui).ask(listOf(JitFeature.MICROPHONE)) { out = it }
        assertThat(ui.explained).isNull()
        assertThat(ui.explainedBlocked).containsExactly(JitFeature.MICROPHONE)
        assertThat(ui.settingsOpened).isEqualTo(0)
        ui.onOpenSettings()
        assertThat(ui.settingsOpened).isEqualTo(1)
        assertThat(out!!.blocked).containsExactly(JitFeature.MICROPHONE)
        assertThat(ui.launched).isNull()
    }

    @Test fun `the outcome is reported exactly once`() {
        val p = FakeProbe()
        val ui = FakeUi(p)
        var calls = 0
        val g = gate(p, ui)
        g.ask(listOf(JitFeature.CAMERA)) { calls++ }
        ui.onContinue()
        g.onSystemResult()
        g.onSystemResult()
        assertThat(calls).isEqualTo(1)
    }
}
