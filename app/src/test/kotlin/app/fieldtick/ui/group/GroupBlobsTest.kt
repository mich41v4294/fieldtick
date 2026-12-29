package app.fieldtick.ui.group

import app.fieldtick.group.OutingId
import app.fieldtick.group.PhotoBlob
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File

class GroupBlobsTest {
    private val photo = File.createTempFile("photo", ".jpg").apply { writeBytes(ByteArray(10)); deleteOnExit() }

    @Test fun thumbnailLowersQualityAndSizeUntilItFitsTheBudget() {
        val calls = ArrayList<Pair<Int, Int>>()
        val t = GroupThumbnailer { _, edge, quality -> calls += edge to quality; ByteArray(if (edge <= 400 && quality <= 62) 50_000 else 90_000) }
        val bytes = t.thumbnail(photo)!!
        assertThat(bytes.size).isAtMost(GroupThumbnailer.MAX_BYTES)
        assertThat(calls.first()).isEqualTo(640 to 78)
        assertThat(calls.all { it.first <= GroupThumbnailer.MAX_EDGE_PX }).isTrue()
        assertThat(calls.last()).isEqualTo(400 to 62)
    }

    @Test fun anUnreadablePhotoOrAnImpossibleBudgetGivesNoThumbnail() {
        assertThat(GroupThumbnailer { _, _, _ -> null }.thumbnail(photo)).isNull()
        assertThat(GroupThumbnailer { _, _, _ -> ByteArray(500_000) }.thumbnail(photo)).isNull()
    }

    @Test fun fullCopyIsTheLargerStrippedPhotoWithinTheCap() {
        val t = GroupThumbnailer { _, edge, _ -> ByteArray(if (edge == 1600) 400_000 else 1) }
        assertThat(t.full(photo)!!.size).isEqualTo(400_000)
        assertThat(GroupThumbnailer { _, _, _ -> ByteArray(9 * 1024 * 1024) }.full(photo)).isNull()
    }

    private class FakeBlobs : GroupBlobApi {
        val added = ArrayList<Triple<OutingId, Int, Int?>>()
        override suspend fun addPhoto(outing: OutingId, thumbnail: ByteArray, full: ByteArray?): PhotoBlob {
            added += Triple(outing, thumbnail.size, full?.size)
            return PhotoBlob("b${added.size}", ByteArray(32), thumbnail.size)
        }
        override fun blobState(blobId: String): Flow<BlobUiState> = flowOf(BlobUiState.Ready)
        override suspend fun readBlob(blobId: String): ByteArray? = null
        override suspend fun requestBlob(blobId: String, allowMetered: Boolean) {}
        override suspend fun cancelBlob(blobId: String) {}
        override val cacheBytes: Flow<Long> = flowOf(0)
        override suspend fun clearCache() {}
    }

    @Test fun senderAttachesThumbnailAndFullCopyOnceAndOnlyInAnOuting() = runBlocking {
        val api = FakeBlobs()
        var outing: OutingId? = null
        val sender = GroupPhotoSender({ api }, { photo }, GroupThumbnailer { _, edge, _ -> ByteArray(if (edge == 1600) 300_000 else 20_000) }, { outing })
        assertThat(sender.blobsFor(listOf("a.jpg"))).isEmpty() // not in an outing
        outing = OutingId("0".repeat(32))
        assertThat(sender.blobsFor(listOf("a.jpg")).single().blobId).isEqualTo("b1")
        assertThat(api.added.single().let { it.second to it.third }).isEqualTo(20_000 to 300_000)
        sender.blobsFor(listOf("a.jpg")) // memoised: no second upload
        assertThat(api.added).hasSize(1)
    }

    @Test fun noBlobApiMeansNoPhotosAreSent() = runBlocking {
        val sender = GroupPhotoSender({ NoGroupBlobs }, { photo }, GroupThumbnailer { _, _, _ -> ByteArray(10) }, { OutingId("0".repeat(32)) })
        assertThat(sender.blobsFor(listOf("a.jpg"))).isEmpty()
    }

    @Test fun powerStatsAreFormattedForTheTestLog() {
        val s = GroupPowerUi(
            sinceMs = 0, transports = listOf(TransportPowerUi("Nearby", bytesTx = 2048, bytesRx = 10, framesTx = 3, framesRx = 4, linksOpened = 2, linkUpMs = 3_725_000, wakeups = 12, modeMs = mapOf("DUTY" to 60_000))),
            eventsIn = 5, eventsOut = 6, eventsPerSecond = 0.5, signs = 7, verifies = 8, aeadOps = 9,
        )
        val text = GroupPowerFormat.text(s, nowMs = 3_600_000)
        assertThat(text).contains("Nearby: tx 2.05\u00A0kB (3 frames), rx 10\u00A0B (4 frames)")
        assertThat(text).contains("link up 1:02:05, wakeups 12")
        assertThat(text).contains("modes: DUTY 1:00")
        assertThat(text).contains("events in 5, out 6, 0.50/s; signs 7, verifies 8, AEAD 9")
        assertThat(text).contains("over 1:00:00")
    }
}
