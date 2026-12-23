package app.fieldtick.data.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class FileStoreTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val store = FileStore(ctx)

    @Test fun photoFilesAreUniqueAndInsidePhotosDir() {
        val a = store.newPhotoFile("find 12/../x")
        val b = store.newPhotoFile("find 12/../x")
        assertThat(a).isNotEqualTo(b)
        assertThat(a.parentFile).isEqualTo(store.photosDir)
        assertThat(FileStore.isSafeName(a.name)).isTrue()
        assertThat(a.name).endsWith(".jpg")
        assertThat(store.photoFile(a.name)).isEqualTo(a)
    }

    @Test fun unsafeNamesRejected() {
        for (bad in listOf("", ".", "..", "../x.jpg", "a/b.jpg", "a\\b", "x\u0000y", "a\nb")) {
            assertThat(FileStore.isSafeName(bad)).isFalse()
        }
        assertThrows(IllegalArgumentException::class.java) { store.photoFile("../../databases/fieldtick.db") }
        assertThat(store.deletePhotos(listOf("../x"))).isEqualTo(0)
    }

    @Test fun sanitizeKeepsCzechLetters() {
        assertThat(FileStore.sanitizeFileName("Jáchymov – šachta č. 1/2.gpx")).isEqualTo("Jáchymov _ šachta č. 1_2.gpx")
        assertThat(FileStore.sanitizeFileName("...")).isEqualTo("file")
        assertThat(FileStore.sanitizeFileName("../../etc/passwd")).doesNotContain("/")
    }

    @Test fun cleanupRemovesOnlyOldTransientFiles() {
        val old = store.newExportFile("old.csv").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 48 * 3_600_000L) }
        val fresh = store.newExportFile("fresh.csv").apply { writeText("x") }
        val oldBackup = store.newBackupFile("b.zip").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 48 * 3_600_000L) }
        val photo = store.newPhotoFile().apply { writeText("x"); setLastModified(0) }
        assertThat(store.cleanupTransient()).isEqualTo(2)
        assertThat(old.exists()).isFalse()
        assertThat(oldBackup.exists()).isFalse()
        assertThat(fresh.exists()).isTrue()
        assertThat(photo.exists()).isTrue()
    }

    @Test fun newExportFileReplacesExisting() {
        val a = store.newExportFile("same.gpx").apply { writeText("old") }
        val b = store.newExportFile("same.gpx")
        assertThat(b).isEqualTo(a)
        assertThat(b.exists()).isFalse()
    }

    @Test fun authorityUsesPackageName() {
        assertThat(store.authority).isEqualTo(ctx.packageName + ".fileprovider")
        assertThat(store.capturesDir).isEqualTo(File(ctx.getExternalFilesDir(null), "captures"))
    }
}
