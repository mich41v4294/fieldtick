package app.fieldtick.wear.faces

import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Test

private fun face(id: String, version: Long = 20_002) = BundledFace(
    id = id,
    packageName = "app.example.watchfacepush.$id",
    versionCode = version,
    apkAsset = "watchfaces/$id.apk",
    previewAsset = "watchfaces/$id.png",
    token = "token-$id",
    names = mapOf("" to "Face $id", "cs" to "Ciferník $id"),
)

/** The Watch Face Push system API as a fake with the Wear OS 6 limit of one slot. */
private class FakeBackend(private val slotLimit: Int = 1) : FacePushBackend {
    val installed = mutableListOf<InstalledFace>()
    var activePackage: String? = null
    val calls = mutableListOf<String>()
    var failWith: FacePushError? = null
    private var nextSlot = 1

    private fun fail() = failWith?.let { throw FacePushException(it) }

    override suspend fun slots() = PushSlots(installed.toList(), slotLimit - installed.size)

    override suspend fun add(apk: File, token: String): InstalledFace {
        fail()
        calls += "add:${apk.name}:$token"
        check(installed.size < slotLimit)
        val pkg = apk.name.removeSuffix(".apk")
        return InstalledFace("slot${nextSlot++}", pkg, 20_002).also { installed += it }
    }

    override suspend fun update(slotId: String, apk: File, token: String): InstalledFace {
        fail()
        calls += "update:$slotId:${apk.name}"
        val i = installed.indexOfFirst { it.slotId == slotId }
        val updated = installed[i].copy(packageName = apk.name.removeSuffix(".apk"), versionCode = 30_002)
        installed[i] = updated
        return updated
    }

    override suspend fun isActive(packageName: String) = packageName == activePackage

    override suspend fun setActive(slotId: String) {
        calls += "active:$slotId"
        activePackage = installed.first { it.slotId == slotId }.packageName
    }
}

class WatchFaceControllerTest {
    private val analog = face("analog")
    private val digital = face("digital")
    private val backend = FakeBackend()
    // The fake names a file after the package so it can "install" it.
    private val apks = FaceApkSource { File(it.packageName + ".apk") }
    private val controller = WatchFaceController(listOf(analog, digital), backend, apks)

    @Test fun `empty slot adds the face`() = runTest {
        val r = controller.install(analog)
        assertThat(backend.calls).containsExactly("add:${analog.packageName}.apk:token-analog")
        assertThat(r.changed).isTrue()
        assertThat(r.alreadyActive).isFalse()
    }

    @Test fun `another face in the only slot is replaced by update`() = runTest {
        controller.install(analog)
        backend.calls.clear()
        controller.install(digital)
        assertThat(backend.calls).containsExactly("update:slot1:${digital.packageName}.apk")
    }

    @Test fun `replacing the active face keeps it active without a permission`() = runTest {
        controller.install(analog)
        backend.activePackage = analog.packageName
        val r = controller.install(digital)
        assertThat(r.alreadyActive).isTrue()
    }

    @Test fun `the same version is not pushed again`() = runTest {
        controller.install(analog)
        backend.calls.clear()
        val r = controller.install(analog)
        assertThat(backend.calls).isEmpty()
        assertThat(r.changed).isFalse()
        assertThat(r.slotId).isEqualTo("slot1")
    }

    @Test fun `a newer bundled version updates the installed one`() = runTest {
        controller.install(analog)
        backend.calls.clear()
        val r = WatchFaceController(listOf(face("analog", 20_003), digital), backend, apks).install(face("analog", 20_003))
        assertThat(backend.calls).containsExactly("update:slot1:${analog.packageName}.apk")
        assertThat(r.changed).isTrue()
    }

    @Test fun `full slots with nothing of ours to replace is reported`() = runTest {
        val none = FakeBackend(slotLimit = 0)
        val e = runCatching { WatchFaceController(listOf(analog), none, apks).install(analog) }.exceptionOrNull() as FacePushException
        assertThat(e.error).isEqualTo(FacePushError.SLOT_FULL)
    }

    @Test fun `system errors reach the caller with their kind`() = runTest {
        backend.failWith = FacePushError.INVALID_TOKEN
        val e = runCatching { controller.install(analog) }.exceptionOrNull() as FacePushException
        assertThat(e.error).isEqualTo(FacePushError.INVALID_TOKEN)
    }

    @Test fun `status reports installed, active and outdated faces`() = runTest {
        controller.install(analog)
        backend.activePackage = analog.packageName
        val status = controller.status()
        assertThat(status.stateOf(analog)).isEqualTo(FaceState.ACTIVE)
        assertThat(status.stateOf(digital)).isEqualTo(FaceState.NOT_INSTALLED)
        assertThat(status.stateOf(face("analog", 20_003))).isEqualTo(FaceState.UPDATE_AVAILABLE)
        backend.activePackage = null
        assertThat(controller.status().stateOf(analog)).isEqualTo(FaceState.INSTALLED)
    }

    @Test fun `updating after an app update touches only older installed faces`() = runTest {
        controller.install(analog)
        backend.calls.clear()
        assertThat(controller.updateInstalled()).isEqualTo(0)
        val newer = WatchFaceController(listOf(face("analog", 20_003)), backend, apks)
        assertThat(newer.updateInstalled()).isEqualTo(1)
        assertThat(backend.calls).containsExactly("update:slot1:${analog.packageName}.apk")
        // Bundled faces that are no longer shipped are left alone.
        backend.calls.clear()
        assertThat(WatchFaceController(listOf(digital), backend, apks).updateInstalled()).isEqualTo(0)
    }

    @Test fun `plan chooses add or update`() {
        val slots = PushSlots(listOf(InstalledFace("s", analog.packageName, 20_002)), remaining = 0)
        assertThat(PushPlan.choose(slots, analog)).isEqualTo(PushPlan.Installed("s"))
        assertThat(PushPlan.choose(slots, digital)).isEqualTo(PushPlan.Update("s"))
        assertThat(PushPlan.choose(PushSlots(emptyList(), 1), analog)).isEqualTo(PushPlan.Add)
        assertThat(PushPlan.choose(PushSlots(emptyList(), 0), analog)).isEqualTo(PushPlan.SlotFull)
    }

    @Test fun `names fall back to the default language`() {
        assertThat(analog.name("cs")).isEqualTo("Ciferník analog")
        assertThat(analog.name("de")).isEqualTo("Face analog")
    }
}
