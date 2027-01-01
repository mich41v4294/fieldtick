package app.fieldtick.wear.faces

import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchFaceCatalogueTest {
    @Test fun `parses the catalogue the build writes`() {
        val faces = WatchFaceCatalogue.parse(
            """{"faces":[{"id":"a","package":"p.watchfacepush.a","versionCode":20002,"apk":"watchfaces/a.apk",
            "preview":"watchfaces/a.png","token":"t","names":{"":"A","cs":"Á"}}]}""",
        )
        assertThat(faces.single().packageName).isEqualTo("p.watchfacepush.a")
        assertThat(faces.single().versionCode).isEqualTo(20_002L)
        assertThat(faces.single().name("cs")).isEqualTo("Á")
    }

    /**
     * Build check: the merged assets of this very build hold the catalogue, and every flavour of :wear-watchface is in it, with its
     * APK, preview and token (the tokens come from the official validator, so an entry means the face passed it).
     */
    @Test fun `every watch face flavour is embedded with apk preview and token`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val faces = WatchFaceCatalogue.load(context)
        val flavours = java.io.File(System.getProperty("user.dir"), "../wear-watchface/src").listFiles { f ->
            f.isDirectory && f.name != "main" && java.io.File(f, "res/raw/watchface.xml").isFile
        }!!.map { it.name }
        assertThat(flavours).isNotEmpty()
        assertThat(faces.map { it.id }).containsExactlyElementsIn(flavours)
        for (f in faces) {
            assertThat(f.packageName).isEqualTo("app.fieldtick.watchfacepush.${f.id}")
            assertThat(f.token).isNotEmpty()
            assertThat(context.assets.open(f.apkAsset).use { it.readBytes().size }).isGreaterThan(1_000)
            assertThat(context.assets.open(f.previewAsset).use { it.readBytes().size }).isGreaterThan(1_000)
            assertThat(f.names).containsKey("")
        }
    }
}
