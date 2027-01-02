package app.fieldtick.wearbridge

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchFacesProtocolTest {
    @Test fun pathsAndStatusOrdinalsArePinned() {
        assertThat(WearPaths.FACES_REQUEST).isEqualTo("/fieldtick/faces/request")
        assertThat(WearPaths.FACES_REPLY).isEqualTo("/fieldtick/faces/reply")
        assertThat(WearPaths.OPEN_FACES_URI).isEqualTo("fieldtick://watch/faces")
        assertThat(WearPaths.FACES_REQUEST).startsWith(WearPaths.PREFIX + "/")
        assertThat(WatchFacesStatus.entries.map { it.name to it.ordinal }).containsExactly("READY" to 0, "NEEDS_WEAR_6" to 1).inOrder()
    }

    @Test fun requestRoundTripAndGoldenBytes() {
        val r = WatchFacesRequest(0x0102030405060708)
        assertThat(WatchFacesRequest.decode(r.encode())).isEqualTo(r)
        assertThat(r.encode().joinToString("") { "%02x".format(it) }).isEqualTo("010807060504030201")
        assertThat(WatchFacesRequest.decode(r.encode() + byteArrayOf(9, 9))).isEqualTo(r)
        assertThat(WatchFacesRequest.decode(byteArrayOf(1, 2))).isNull()
        assertThat(WatchFacesRequest.decode(byteArrayOf(2) + ByteArray(8))).isNull()
    }

    @Test fun replyRoundTrip() {
        val withName = WatchFacesReply(7, WatchFacesStatus.READY, "Minimální")
        assertThat(WatchFacesReply.decode(withName.encode())).isEqualTo(withName)
        val old = WatchFacesReply(8, WatchFacesStatus.NEEDS_WEAR_6)
        assertThat(WatchFacesReply.decode(old.encode())).isEqualTo(old)
    }

    @Test fun replyDecoderToleratesOlderAndNewerSenders() {
        // A sender without the name field, and one with extra trailing bytes.
        val bare = WatchFacesReply(5, WatchFacesStatus.READY, "x").encode().copyOf(WatchFacesReply.SIZE_MIN)
        assertThat(WatchFacesReply.decode(bare)).isEqualTo(WatchFacesReply(5, WatchFacesStatus.READY))
        val longer = WatchFacesReply(5, WatchFacesStatus.READY, "x").encode() + byteArrayOf(1, 2, 3)
        assertThat(WatchFacesReply.decode(longer)).isEqualTo(WatchFacesReply(5, WatchFacesStatus.READY, "x"))
    }

    @Test fun replyRejectsUnknownVersionStatusAndShortInput() {
        val ok = WatchFacesReply(1, WatchFacesStatus.READY).encode()
        assertThat(WatchFacesReply.decode(ok.copyOf().also { it[0] = 2 })).isNull()
        assertThat(WatchFacesReply.decode(ok.copyOf().also { it[9] = 9 })).isNull()
        assertThat(WatchFacesReply.decode(ok.copyOf(5))).isNull()
    }

    @Test fun overlongNameIsCutOnACharacterBoundary() {
        val reply = WatchFacesReply(1, WatchFacesStatus.READY, "ě".repeat(200))
        val decoded = WatchFacesReply.decode(reply.encode())!!
        assertThat(decoded.installedFace).isNotEmpty()
        assertThat(decoded.installedFace!!.all { it == 'ě' }).isTrue()
    }

    @Test fun resultFollowsTheReplyAndTheRemoteOpen() {
        val ready = WatchFacesReply(1, WatchFacesStatus.READY, "Classic")
        assertThat(WatchFacesResult.of(ready, true)).isEqualTo(WatchFacesResult(WatchFacesOpen.OPENED, "Classic"))
        assertThat(WatchFacesResult.of(ready, false)).isEqualTo(WatchFacesResult(WatchFacesOpen.FAILED, "Classic"))
        assertThat(WatchFacesResult.of(null, true).open).isEqualTo(WatchFacesOpen.NOT_CONNECTED)
        assertThat(WatchFacesResult.of(WatchFacesReply(1, WatchFacesStatus.NEEDS_WEAR_6), true).open).isEqualTo(WatchFacesOpen.NEEDS_WEAR_6)
    }
}
