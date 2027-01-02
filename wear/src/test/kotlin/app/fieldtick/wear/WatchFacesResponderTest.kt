package app.fieldtick.wear

import android.content.Intent
import android.net.Uri
import app.fieldtick.wear.faces.BundledFace
import app.fieldtick.wear.faces.FacesStatus
import app.fieldtick.wear.faces.InstalledFace
import app.fieldtick.wear.faces.PushSlots
import app.fieldtick.wearbridge.WatchFacesRequest
import app.fieldtick.wearbridge.WatchFacesStatus
import app.fieldtick.wearbridge.WearPaths
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchFacesResponderTest {
    private fun face(id: String) = BundledFace(
        id, "app.example.watchfacepush.$id", 20_002, "watchfaces/$id.apk", "watchfaces/$id.png", "t",
        mapOf("" to "Face $id", "cs" to "Ciferník $id"),
    )

    private val bundled = listOf(face("a"), face("b"))
    private val request = WatchFacesRequest(42)

    @Test fun `a watch without Watch Face Push says it needs Wear OS 6`() {
        val reply = WatchFacesResponder.reply(request, supported = false, status = null, bundled = bundled, language = "en")
        assertThat(reply.requestId).isEqualTo(42)
        assertThat(reply.status).isEqualTo(WatchFacesStatus.NEEDS_WEAR_6)
        assertThat(reply.installedFace).isNull()
    }

    @Test fun `a supported watch with nothing installed is ready without a name`() {
        val reply = WatchFacesResponder.reply(request, true, FacesStatus(PushSlots(emptyList(), 1), null), bundled, "en")
        assertThat(reply.status).isEqualTo(WatchFacesStatus.READY)
        assertThat(reply.installedFace).isNull()
    }

    @Test fun `the installed face is named in the watch language`() {
        val slots = PushSlots(listOf(InstalledFace("s1", "app.example.watchfacepush.b", 20_002)), 0)
        assertThat(WatchFacesResponder.reply(request, true, FacesStatus(slots, null), bundled, "en").installedFace).isEqualTo("Face b")
        assertThat(WatchFacesResponder.reply(request, true, FacesStatus(slots, "app.example.watchfacepush.b"), bundled, "cs").installedFace)
            .isEqualTo("Ciferník b")
    }

    @Test fun `a failed system query still answers ready`() {
        val reply = WatchFacesResponder.reply(request, true, status = null, bundled = bundled, language = "en")
        assertThat(reply.status).isEqualTo(WatchFacesStatus.READY)
        assertThat(reply.installedFace).isNull()
    }

    @Test fun `a throwing controller or catalogue still answers ready without a name`() = runTest {
        val failing = WatchFacesResponder.respond(request, true, status = { error("no controller") }, bundled = { bundled }, language = "en")
        assertThat(failing.requestId).isEqualTo(42)
        assertThat(failing.status).isEqualTo(WatchFacesStatus.READY)
        assertThat(failing.installedFace).isNull()
        val slots = PushSlots(listOf(InstalledFace("s1", "app.example.watchfacepush.b", 20_002)), 0)
        val noCatalogue = WatchFacesResponder.respond(request, true, status = { FacesStatus(slots, null) }, bundled = { error("bad catalogue") }, language = "en")
        assertThat(noCatalogue.status).isEqualTo(WatchFacesStatus.READY)
        assertThat(noCatalogue.installedFace).isNull()
        val unsupported = WatchFacesResponder.respond(request, false, status = { error("not called") }, bundled = { error("not called") }, language = "en")
        assertThat(unsupported.status).isEqualTo(WatchFacesStatus.NEEDS_WEAR_6)
        assertThat(WatchFacesResponder.respond(request, true, status = { FacesStatus(slots, null) }, bundled = { bundled }, language = "en").installedFace)
            .isEqualTo("Face b")
    }

    @Test fun `a face that is not ours is not named`() {
        val slots = PushSlots(listOf(InstalledFace("s1", "com.other.face", 1)), 0)
        assertThat(WatchFacesResponder.reply(request, true, FacesStatus(slots, "com.other.face"), bundled, "en").installedFace).isNull()
    }

    @Test fun `only the faces deep link opens the Watch faces page`() {
        val faces = Intent(Intent.ACTION_VIEW, Uri.parse(WearPaths.OPEN_FACES_URI))
        val plain = Intent(Intent.ACTION_VIEW, Uri.parse(WearPaths.OPEN_APP_URI))
        assertThat(WatchPages.isFacesIntent(faces)).isTrue()
        assertThat(WatchPages.isFacesIntent(plain)).isFalse()
        assertThat(WatchPages.isFacesIntent(Intent(Intent.ACTION_MAIN))).isFalse()
        assertThat(WatchPages.isFacesIntent(null)).isFalse()
    }
}
