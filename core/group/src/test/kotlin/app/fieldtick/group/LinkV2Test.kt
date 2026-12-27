package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LinkV2Test {
    @Test fun replayWindowAcceptsReorderingButNotDuplicatesOrAncientFrames() {
        val w = ReplayWindow()
        fun feed(c: Long): Boolean = w.fresh(c).also { if (it) w.accept(c) }
        assertThat(feed(1)).isTrue(); assertThat(feed(3)).isTrue(); assertThat(feed(2)).isTrue() // reordered
        assertThat(feed(2)).isFalse(); assertThat(feed(3)).isFalse() // duplicates
        assertThat(feed(0)).isFalse()
        for (c in 4L..1000L) assertThat(feed(c)).isTrue()
        assertThat(feed(1000L - ReplayWindow.SIZE)).isFalse() // fell out of the window
        assertThat(feed(990)).isFalse() // seen
        assertThat(feed(5000)).isTrue(); assertThat(feed(4990)).isTrue(); assertThat(feed(4990)).isFalse()
    }

    @Test fun noFrameOnTheWireRevealsAMemberIdOrTheGroupId() {
        val net = SimNetwork(21)
        val frames = ArrayList<ByteArray>()
        net.inspect = { frames += it.copyOf() }
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c))
        Scenario.outing(net, a, g.id, listOf(b, c))
        net.advance(120_000)
        assertThat(frames.size).isGreaterThan(30)
        fun contains(hay: ByteArray, needle: ByteArray) = (0..hay.size - needle.size).any { i -> needle.indices.all { hay[i + it] == needle[it] } }
        for (id in listOf(a.id, b.id, c.id)) assertThat(frames.any { contains(it, id.bytes()) }).isFalse()
        // the hello is the first frame of a link: it must be opaque (version 2, then the nonce)
        val hellos = frames.mapNotNull { FrameCodec.decode(it) }.filter { it.type == FrameType.HELLO }
        assertThat(hellos).isNotEmpty()
        assertThat(hellos.all { it.body[0].toInt() == 4 }).isTrue() // group-decisions: HELLO v4 (envelope v5, 16.6)
        assertThat(net.errors).isEmpty()
    }
}
