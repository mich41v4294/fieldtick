package app.fieldtick.ui.records

import android.graphics.Bitmap
import app.fieldtick.qr.label.LabelContent
import app.fieldtick.qr.label.LabelFormat
import app.fieldtick.sessions.model.LabelOutputKind
import app.fieldtick.sessions.model.LabelRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Test
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class LabelJobsTest : RecordsTestBase() {
    private fun labels(n: Int) = List(n) {
        LabelContent("0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f%02x".format(it), "Find $it", "12. 7. 2026", "1,84 µSv/h")
    }

    private fun request(n: Int, output: LabelOutputKind, format: LabelFormat = LabelFormat.LABEL_50x30) =
        LabelRequest(labels(n), format, includeNote = false, startCell = 0, output = output)

    private fun TestScope.detail(id: Long) = FindDetailViewModel(
        id, store, files, app, dispatchers, ZoneOffset.UTC,
        renderCard = { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888) },
        hintText = { "hint:${it.hint}" },
    )

    @Test fun oneImageIsSharedAsOneFile() = test {
        val e = LabelJobs.run(request(1, LabelOutputKind.SHARE_PNG), files, dispatcher)
        e as RecordsEffect.ShareFile
        assertThat(e.mime).isEqualTo("image/png")
        assertThat(e.file.name).endsWith(".png")
        assertThat(e.file.exists()).isTrue()
    }

    @Test fun severalImagesAreSharedTogetherInTheirOwnFiles() = test {
        val e = LabelJobs.run(request(3, LabelOutputKind.SHARE_PNG), files, dispatcher)
        e as RecordsEffect.ShareFiles
        assertThat(e.files).hasSize(3)
        assertThat(e.files.map { it.name }).containsExactly("fieldtick-label-1.png", "fieldtick-label-2.png", "fieldtick-label-3.png").inOrder()
        // Each export sits in its own directory, so two shares never overwrite each other.
        assertThat(e.files.map { it.parentFile }.toSet()).hasSize(3)
    }

    @Test fun aSheetOfImagesFollowsThePageCount() = test {
        val e = LabelJobs.run(request(30, LabelOutputKind.SHARE_PNG, LabelFormat.A4_3X8), files, dispatcher)
        assertThat((e as RecordsEffect.ShareFiles).files).hasSize(2)
    }

    @Test fun emptyBatchIsRefused() = test {
        val r = runCatching { LabelJobs.run(request(0, LabelOutputKind.SHARE_PNG), files, dispatcher) }
        assertThat(r.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test fun detailViewModelTurnsARequestIntoAnEffect() = test {
        val fid = store.addFind(find(null))
        val vm = track(detail(fid)).also { track(it, it.state) }
        vm.onMakeLabels(request(1, LabelOutputKind.SHARE_PNG))
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.ShareFile>().mime).isEqualTo("image/png")
    }

    @Test fun storeFindsFindsByUuid() = test {
        val fid = store.addFind(find(null))
        val uuid = store.finds.value.getValue(fid).uuid
        assertThat(store.findIdForUuid(uuid)).isEqualTo(fid)
        assertThat(store.findIdForUuid("00000000-0000-4000-8000-000000000000")).isNull()
        assertThat(store.findUuids()).containsExactly(fid, uuid)
    }
}
