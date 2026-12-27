package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The per-find `publishable` flag (GROUP_MODE.md section 15): carried inside the signed `Find` / `FindEdit` events (envelope v3),
 * folded per find in the owner's seq order, false for events of older (v2) peers, and impossible for a relay to change.
 */
class PublishableFlagTest {
    private fun uuid(i: Int) = "00000000-0000-0000-0000-" + i.toString().padStart(12, '0')

    private fun find(net: SimNetwork, i: Int, name: String, publishable: Boolean, tMs: Long = net.wallNow()) =
        FindSnapshot(uuid(i), tMs, 50.0, 14.0, 5f, name, "", 900, 400, 2.0, 1, publishable = publishable)

    private fun SimNode.found(o: OutingId, i: Int): GroupFind? = exec { store.finds(o) }.firstOrNull { it.findUuid == uuid(i) && !it.deleted }

    @Test fun theFlagTravelsWithFindsAndEditsAndConverges() {
        val net = SimNetwork(41)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c))
        net.cut(a, c) // from now on C hears A only through B
        val o = Scenario.outing(net, a, g.id, listOf(b, c))
        a.feed.onFind(find(net, 1, "group-level", publishable = false))
        a.feed.onFind(find(net, 2, "public-level", publishable = true))
        assertThat(net.settle(g.id)).isTrue()
        for (n in listOf(a, b, c)) {
            assertThat(n.found(o.id, 1)!!.publishable).isFalse()
            assertThat(n.found(o.id, 2)!!.publishable).isTrue()
        }
        // Group -> Public and Public -> Group are edits of the same find
        a.feed.onFindEdited(find(net, 1, "group-level", publishable = true))
        a.feed.onFindEdited(find(net, 2, "renamed", publishable = false))
        assertThat(net.settle(g.id)).isTrue()
        for (n in listOf(a, b, c)) {
            assertThat(n.found(o.id, 1)!!.publishable).isTrue()
            assertThat(n.found(o.id, 2)!!.publishable).isFalse()
            assertThat(n.found(o.id, 2)!!.name).isEqualTo("renamed")
        }
        // the envelopes on the wire are of this build's version (v3 introduced the flag; v4 since group-orgs)
        val env = c.exec { c.store.envelopes(StreamId(o.id.hex, a.id), 1, 10_000, 10_000) }.first { it.type == EventType.FIND }
        assertThat(EnvelopeCodec.peekVersion(env.bytes)).isEqualTo(EnvelopeCodec.VERSION)
        assertThat(net.errors).isEmpty()
    }

    @Test fun aFindOfAnOlderPeerWithoutTheFieldIsNotPublishableAndItsEditsKeepTheFlag() {
        val net = SimNetwork(42)
        val a = net.node("A"); val old = net.node("Old", audit = false)
        Scenario.linkAll(net, listOf(a, old))
        val g = Scenario.formGroup(net, a, listOf(old))
        val o = Scenario.outing(net, a, g.id, listOf(old))
        net.advance(20_000)
        // "Old" plays a v2 build: v2 envelopes with v2 payloads (no publishable field), written under seqs it never used
        val key = old.exec { old.store.loadKey(g.id, o.id.hex, 0)!! }
        val kdf = Kdf(old.crypto)
        fun v2(seq: Long, e: GroupEvent): ByteArray {
            val (t, p) = EventCodec.encode(e, version = 2)
            return EnvelopeCodec.build(old.crypto, kdf, g.id, o.id.hex, 0, seq, t, net.wallNow(), p, key, version = 2).bytes
        }
        val made = GroupEvent.FindMade(old.id, 50_000, 1, uuid(7), net.wallNow(), 1, 2, 3, "old find", "", 1, 1, null, 0, emptyList(), publishable = true)
        assertThat(a.exec { a.engine.ingestForTest(v2(50_000, made)) }).isEqualTo(GroupEngine.Ing.APPLIED)
        assertThat(a.found(o.id, 7)!!.publishable).isFalse()
        val edit = GroupEvent.FindEdited(old.id, 50_001, 2, uuid(7), "renamed", null, null, publishable = true)
        assertThat(a.exec { a.engine.ingestForTest(v2(50_001, edit)) }).isEqualTo(GroupEngine.Ing.APPLIED)
        assertThat(a.found(o.id, 7)!!.name).isEqualTo("renamed")
        assertThat(a.found(o.id, 7)!!.publishable).isFalse()
        // stored v2 envelopes still load after a restart: the next edit is folded onto the reloaded v2 Find
        a.crash(); a.restart()
        net.advance(5_000)
        val again = GroupEvent.FindEdited(old.id, 50_002, 3, uuid(7), "again", null, null)
        assertThat(a.exec { a.engine.ingestForTest(v2(50_002, again)) }).isEqualTo(GroupEngine.Ing.APPLIED)
        assertThat(a.found(o.id, 7)!!.name).isEqualTo("again")
        assertThat(a.found(o.id, 7)!!.publishable).isFalse()
    }

    @Test fun aRelayThatFlipsTheFlagIsCaughtByTheSignature() {
        val net = SimNetwork(43)
        val a = net.node("A"); val b = net.node("B"); val relay = net.node("R", audit = false) // it re-uses A's nonce on purpose
        Scenario.linkAll(net, listOf(a, b, relay))
        val g = Scenario.formGroup(net, a, listOf(b, relay))
        val o = Scenario.outing(net, a, g.id, listOf(b, relay))
        net.advance(20_000)
        net.cut(a, b); net.cut(b, relay) // B is away while A's find reaches the relay
        a.feed.onFind(find(net, 1, "group-level", publishable = false))
        net.advance(60_000)
        val genuine = relay.exec { relay.store.envelopes(StreamId(o.id.hex, a.id), 1, 10_000, 10_000) }.first { it.type == EventType.FIND }
        val h = EnvelopeCodec.parse(genuine.bytes)!!
        // The relay is a member: it holds the outing key, derives A's event key and can re-encrypt a changed body under the
        // same nonce and header. AES-GCM then verifies; only A's signature over header || ciphertext can catch it.
        val key = relay.exec { relay.store.loadKey(g.id, o.id.hex, h.gen)!! }
        val kdf = Kdf(relay.crypto)
        val eventKey = kdf.eventKey(key, a.id)
        val plain = relay.crypto.open(eventKey, kdf.eventNonce(h.seq), h.aad, h.ciphertext)!!
        assertThat((EventCodec.decode(h.type, plain, a.id, h.seq, h.hlcMs, h.version) as GroupEvent.FindMade).publishable).isFalse()
        val flipped = plain.copyOf().also { it[it.size - 1] = 1 }
        assertThat((EventCodec.decode(h.type, flipped, a.id, h.seq, h.hlcMs, h.version) as GroupEvent.FindMade).publishable).isTrue()
        val resealed = relay.crypto.seal(eventKey, kdf.eventNonce(h.seq), h.aad, flipped)
        assertThat(resealed.size).isEqualTo(h.ctLen)
        val forged = h.aad + resealed + h.signature
        assertThat(EnvelopeCodec.parse(forged)).isNotNull()
        assertThat(relay.crypto.open(eventKey, kdf.eventNonce(h.seq), h.aad, resealed)).isEqualTo(flipped) // AEAD alone would accept it
        assertThat(b.exec { b.engine.ingestForTest(forged) }).isEqualTo(GroupEngine.Ing.DROPPED)

        // Downgrade: rewrite the header to v2 (where the flag is absent) and re-encrypt the v2 body: the signature fails too.
        val v2Plain = plain.copyOf(plain.size - 1)
        val prefix = h.aad.copyOf(h.aad.size - ByteWriter().varint(h.ctLen).size).also { it[0] = 2 } // the header without its ctLen varint
        val headerV2 = ByteWriter().raw(prefix).varint(v2Plain.size + 16).toByteArray()
        val v2Ct = relay.crypto.seal(eventKey, kdf.eventNonce(h.seq), headerV2, v2Plain)
        val downgraded = headerV2 + v2Ct + h.signature
        assertThat(EnvelopeCodec.parse(downgraded)!!.version).isEqualTo(2)
        assertThat(b.exec { b.engine.ingestForTest(downgraded) }).isEqualTo(GroupEngine.Ing.DROPPED)
        assertThat(b.found(o.id, 1)).isNull()

        // The genuine envelope still arrives and B shows the find as not publishable.
        net.heal(a, b); net.heal(b, relay)
        assertThat(net.settle(g.id)).isTrue()
        assertThat(b.found(o.id, 1)!!.publishable).isFalse()
        assertThat(net.errors).isEmpty()
    }

    @Test fun anExplicitGroupChoiceSharesWithAutoShareOffAndPrivateFindsAreNeverSent() {
        val net = SimNetwork(44)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.engine.updateSettings(GroupSettings(autoShareFinds = false))
        a.feed.onFind(find(net, 1, "made", publishable = false))
        a.feed.onFindEdited(find(net, 1, "renamed", publishable = false)) // a rename is no choice of level
        assertThat(net.settle(g.id)).isTrue()
        assertThat(b.found(o.id, 1)).isNull()
        // the user picks Group: shared although automatic sharing is off
        a.feed.onFindEdited(find(net, 1, "renamed", publishable = false).copy(shareExplicitly = true))
        assertThat(net.settle(g.id)).isTrue()
        assertThat(b.found(o.id, 1)!!.publishable).isFalse()
        // Public later: an edit with the flag
        a.feed.onFindEdited(find(net, 1, "renamed", publishable = true).copy(shareExplicitly = true))
        assertThat(net.settle(g.id)).isTrue()
        assertThat(b.found(o.id, 1)!!.publishable).isTrue()
        // Private: withdrawn, and a private find is never sent, explicit or not
        a.feed.onFindEdited(find(net, 1, "renamed", publishable = false).copy(isPrivate = true, shareExplicitly = true))
        a.feed.onFindEdited(find(net, 2, "secret", publishable = false).copy(isPrivate = true, shareExplicitly = true))
        a.engine.updateSettings(GroupSettings(autoShareFinds = true))
        a.feed.onFind(find(net, 3, "secret too", publishable = true).copy(isPrivate = true))
        assertThat(net.settle(g.id)).isTrue()
        assertThat(b.found(o.id, 1)).isNull()
        assertThat(b.exec { b.store.finds(o.id) }.map { it.findUuid }).containsNoneOf(uuid(2), uuid(3))
        assertThat(net.errors).isEmpty()
    }

    @Test fun renamingAnOldFindDuringAnOutingDoesNotShareItButAFindOfTheOutingIs() {
        val net = SimNetwork(45)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        // autoShare is on (default); find 1 was made two days ago, find 2 during the outing but its first send was missed
        a.feed.onFindEdited(find(net, 1, "old", publishable = true, tMs = net.wallNow() - 2 * 86_400_000L))
        a.feed.onFindEdited(find(net, 2, "new", publishable = false))
        assertThat(net.settle(g.id)).isTrue()
        assertThat(b.found(o.id, 1)).isNull()
        assertThat(b.found(o.id, 2)).isNotNull()
        // choosing the level of the old find explicitly does share it
        a.feed.onFindEdited(find(net, 1, "old", publishable = true, tMs = net.wallNow() - 2 * 86_400_000L).copy(shareExplicitly = true))
        assertThat(net.settle(g.id)).isTrue()
        assertThat(b.found(o.id, 1)!!.publishable).isTrue()
        assertThat(net.errors).isEmpty()
    }

    @Test fun editsAndDeletesAfterTheOutingEndedReachTheGroupsCopiesAtTheNextSync() {
        val net = SimNetwork(46)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.feed.onFind(find(net, 1, "kept name", publishable = false))
        a.feed.onFind(find(net, 2, "to delete", publishable = true))
        assertThat(net.settle(g.id)).isTrue()
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true) // the group screen is open, so they keep syncing
        a.exec { a.repo.leaveOuting(o.id) }; b.exec { b.repo.leaveOuting(o.id) }
        assertThat(net.settle(g.id)).isTrue()
        assertThat(net.until(120_000) { a.exec { a.store.outings(g.id) }.single { it.id == o.id }.state == OutingState.ENDED }).isTrue()
        assertThat(a.exec { a.store.outings(g.id) }.single { it.id == o.id }.state).isEqualTo(OutingState.ENDED)
        // apart, after the outing: A renames one find, makes it Public, and deletes the other
        net.cut(a, b)
        a.feed.onFindEdited(find(net, 1, "renamed later", publishable = true))
        a.feed.onFindDeleted(uuid(2))
        a.feed.onFindEdited(find(net, 3, "never shared", publishable = true)) // not part of the ended outing: nothing to send
        net.advance(30_000)
        assertThat(b.found(o.id, 1)!!.name).isEqualTo("kept name")
        // they meet again (the group screen asks for a sync): the ended outing's streams sync as well
        net.heal(a, b)
        assertThat(net.settle(g.id)).isTrue()
        assertThat(b.found(o.id, 1)!!.name).isEqualTo("renamed later")
        assertThat(b.found(o.id, 1)!!.publishable).isTrue()
        assertThat(b.found(o.id, 2)).isNull()
        assertThat(b.exec { b.store.finds(o.id) }.map { it.findUuid }).doesNotContain(uuid(3))
        // making it Private afterwards withdraws it from the ended outing too
        a.feed.onFindEdited(find(net, 1, "renamed later", publishable = false).copy(isPrivate = true))
        assertThat(net.settle(g.id)).isTrue()
        assertThat(b.found(o.id, 1)).isNull()
        assertThat(net.errors).isEmpty()
    }
}
