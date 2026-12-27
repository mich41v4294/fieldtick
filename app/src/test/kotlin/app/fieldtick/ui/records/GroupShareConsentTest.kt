package app.fieldtick.ui.records

import app.fieldtick.export.CoordinateBlur
import app.fieldtick.export.ExportFind
import app.fieldtick.export.ExportTrackPoint
import app.fieldtick.groupui.model.ShareDestination
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.FindExportFormat
import app.fieldtick.sessions.model.SessionExportFormat
import app.fieldtick.sessions.card.FindCardFormat
import app.fieldtick.sessions.card.FindCardRequest
import app.fieldtick.sessions.card.FindCardStyle
import app.fieldtick.export.FindCard
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Test
import java.time.ZoneOffset

/**
 * Sharing with consent: every public destination of a group outing's data (Žhavá místa export, find cards, public
 * GPX/KML/GeoJSON) includes another member only when that member allowed it, and of their finds only the ones they marked
 * Public (the signed per-find flag); private destinations include everyone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupShareConsentTest : RecordsTestBase() {
    private val janaId = "a".repeat(32)
    private val petrId = "b".repeat(32)
    private val meId = "c".repeat(32)

    private fun pts(lat: Double, lon: Double) = List(5) { i ->
        ExportTrackPoint(wallMs = T0 + i * 1000L, lat = lat + i * 0.0001, lon = lon + i * 0.0001, accuracyM = 4.0, doseRateMicroSvH = 0.2, cps = 10.0)
    }

    private val snapshot = GroupShareSnapshot(
        outingName = "Ore Mountains",
        members = listOf(
            GroupShareMember(meId, "Alex", isMe = true, allowsPublicSharing = false),
            GroupShareMember(janaId, "Jana", isMe = false, allowsPublicSharing = true),
            GroupShareMember(petrId, "Petr", isMe = false, allowsPublicSharing = false),
        ),
        tracks = mapOf(janaId to pts(50.40, 12.90), petrId to pts(50.50, 12.80)),
        finds = listOf(
            GroupShareFind(janaId, ExportFind("Quartz", T0, 50.4011, 12.9011, 1.5, note = "jana note", photoFileName = "j.jpg"), JANA_PUBLIC, publishable = true),
            GroupShareFind(petrId, ExportFind("Pitchblende", T0, 50.5011, 12.8011, 3.5, note = "petr note"), PETR_PUBLIC, publishable = true),
            // Jana allows public sharing, but she kept this one at the Group level
            GroupShareFind(janaId, ExportFind("Autunite", T0, 50.4022, 12.9022, 7.5, note = "group only"), JANA_GROUP, publishable = false),
            GroupShareFind(janaId, null, JANA_NO_POSITION, publishable = true),
        ),
    )

    private companion object {
        const val JANA_PUBLIC = "11111111-1111-4111-8111-111111111111"
        const val JANA_GROUP = "22222222-2222-4222-8222-222222222222"
        const val PETR_PUBLIC = "33333333-3333-4333-8333-333333333333"
        const val JANA_NO_POSITION = "44444444-4444-4444-8444-444444444444"
        const val OUTING = "0123456789abcdef0123456789abcdef"
    }

    private var snapshotCalls = 0
    private val source = object : GroupShareSource {
        override suspend fun snapshot(outingId: String) = run { snapshotCalls++; if (outingId == "o1" || outingId == OUTING) snapshot else null }
    }

    private fun TestScope.detail(id: Long) = SessionDetailViewModel(id, store, files, app, dispatchers, ZoneOffset.UTC, clock = { T0 + 100_000 }, groupShare = source)

    private fun seedGroupSession(): Long {
        val sid = store.addSession(session().copy(groupOutingId = "o1"), walk())
        store.addFind(find(sid).copy(isPrivate = false))
        return sid
    }

    private fun TestScope.shared(format: SessionExportFormat, publish: Boolean): String {
        val vm = track(detail(seedGroupSession())).also { track(it, it.state) }
        advanceUntilIdle()
        if (publish) vm.onExportForSharing(format, 500) else vm.onExport(format, ExportTarget.SHARE)
        advanceUntilIdle()
        return lastEffect<RecordsEffect.ShareFile>().file.readText()
    }

    // ---- pure rules --------------------------------------------------------------------------------

    @Test fun linesNameWhoIsInAndWhoIsLeftOut() {
        val pub = GroupShare.lines(snapshot, ShareDestination.PUBLIC)
        assertThat(pub.includedOthers).containsExactly("Jana")
        assertThat(pub.leftOut).containsExactly("Petr")
        // Jana is in, but her Group-level Autunite stays out: the sheet says so (Petr's find is covered by "Left out: Petr")
        assertThat(pub.leftOutFinds).isEqualTo(1)
        val priv = GroupShare.lines(snapshot, ShareDestination.PRIVATE)
        assertThat(priv.includedOthers).containsExactly("Jana", "Petr").inOrder()
        assertThat(priv.leftOut).isEmpty()
        assertThat(priv.leftOutFinds).isEqualTo(0)
        assertThat(GroupShare.ui(snapshot)!!.publicLines).isEqualTo(pub)
    }

    @Test fun aSoloOutingHasNoLines() {
        val solo = GroupShareSnapshot("x", listOf(GroupShareMember(meId, "Alex", true, false)), emptyMap(), emptyList())
        assertThat(GroupShare.ui(solo)).isNull()
        assertThat(GroupShare.export(null, true, 500).tracks).isEmpty()
    }

    @Test fun publicDataIsBlurredAndStrippedPrivateDataIsExactAndAttributed() {
        val pub = GroupShare.export(snapshot, publish = true, blurMeters = 500)
        assertThat(pub.tracks.map { it.name }).containsExactly("Jana")
        assertThat(pub.finds.map { it.name }).containsExactly("Jana: Quartz") // not Autunite (Group level), not Petr's
        val f = pub.finds.single()
        assertThat(f.note).isEmpty()
        assertThat(f.photoFileName).isNull()
        val b = CoordinateBlur.blur(50.4011, 12.9011, 500)
        assertThat(f.lat).isWithin(1e-7).of(b.lat)
        val priv = GroupShare.export(snapshot, publish = false, blurMeters = 0)
        assertThat(priv.tracks.map { it.name }).containsExactly("Jana", "Petr").inOrder()
        assertThat(priv.finds.map { it.name }).containsExactly("Jana: Quartz", "Petr: Pitchblende", "Jana: Autunite")
        assertThat(priv.finds.first().note).isEqualTo("jana note")
        assertThat(priv.finds.first().lat).isEqualTo(50.4011)
    }

    // ---- public exports (Žhavá místa flow, find share) ---------------------------------------------

    @Test fun publicGpxKmlAndGeoJsonCarryOnlyMembersWhoAllowedIt() = test {
        for (format in listOf(SessionExportFormat.GPX, SessionExportFormat.KML, SessionExportFormat.GEOJSON)) {
            val t = shared(format, publish = true)
            assertThat(t).contains("Jana")
            assertThat(t).contains("Quartz")
            assertThat(t).doesNotContain("Petr")
            assertThat(t).doesNotContain("Pitchblende")
            assertThat(t).doesNotContain("Autunite") // a friend's Group find never reaches Žhavá místa
            assertThat(t).doesNotContain("jana note")
            assertThat(t).doesNotContain(janaId)
            assertThat(t).doesNotContain("50.4011")
            effects.clear()
        }
    }

    @Test fun publicSingleTrackFormatsNeverIncludeMembers() = test {
        for (format in listOf(SessionExportFormat.RCTRK, SessionExportFormat.CSV)) {
            val t = shared(format, publish = true)
            assertThat(t).doesNotContain("Jana")
            assertThat(t).doesNotContain("Petr")
            effects.clear()
        }
    }

    // ---- private destinations ----------------------------------------------------------------------

    @Test fun privateExportIncludesEveryoneByDisplayNameOnly() = test {
        for (format in listOf(SessionExportFormat.GPX, SessionExportFormat.KML, SessionExportFormat.GEOJSON)) {
            val t = shared(format, publish = false)
            assertThat(t).contains("Jana")
            assertThat(t).contains("Petr")
            assertThat(t).contains("Pitchblende")
            assertThat(t).contains("Autunite")
            assertThat(t).doesNotContain(janaId)
            assertThat(t).doesNotContain(petrId)
            assertThat(t).doesNotContain(meId)
            effects.clear()
        }
    }

    // ---- a friend's find kept into my finds ---------------------------------------------------------

    private fun TestScope.findDetail(id: Long) = FindDetailViewModel(
        id, store, files, app, dispatchers, ZoneOffset.UTC,
        renderCard = { android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888) },
        groupShare = source,
    )

    /** A friend's find kept on this phone: the origin names the outing and the member it was kept from. */
    private fun keptFind(label: String, uuid: String, key: String? = GroupShare.keptOrigin(OUTING, mapOf("Jana" to janaId, "Petr" to petrId)[label] ?: "e".repeat(32))) =
        store.addFind(find(null).copy(uuid = uuid, originTripUuid = key, originLabel = label, isPrivate = false))

    private val request = FindCardRequest(
        1, null, FindCardFormat.PORTRAIT,
        FindCard(title = "t", value = "1", unit = "u", ratio = null, secondary = null, device = null, date = "d", place = null, level = AlarmLevel.NONE, footer = "f"),
        FindCardStyle(), includesPlace = false,
    )

    @Test fun findKeptFromAMemberWhoDidNotAllowItCannotBeSharedPublicly() = test {
        val vm = track(findDetail(keptFind("Petr", PETR_PUBLIC))).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onShareCard(request)
        vm.onExport(FindExportFormat.GPX, ExportTarget.SHARE, 500, false)
        vm.onOpenUrl("https://zhava.example/map")
        advanceUntilIdle()
        assertThat(effects.filterIsInstance<RecordsEffect.ShareFile>()).isEmpty()
        assertThat(effects.filterIsInstance<RecordsEffect.OpenUrl>()).isEmpty()
    }

    @Test fun aKeptGroupLevelFindOfAMemberWhoAllowsPublicSharingStillCannotBePublished() = test {
        val vm = track(findDetail(keptFind("Jana", JANA_GROUP))).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onShareCard(request)
        vm.onExport(FindExportFormat.GPX, ExportTarget.SHARE, 500, false)
        vm.onOpenUrl("https://zhava.example/map")
        advanceUntilIdle()
        assertThat(effects.filterIsInstance<RecordsEffect.ShareFile>()).isEmpty()
        assertThat(effects.filterIsInstance<RecordsEffect.OpenUrl>()).isEmpty()
    }

    @Test fun anUnidentifiableGroupFindStaysUnpublishable() = test {
        val vm = track(findDetail(keptFind("Zoe", "55555555-5555-4555-8555-555555555555"))).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onExport(FindExportFormat.KML, ExportTarget.SHARE, 500, false)
        advanceUntilIdle()
        assertThat(effects.filterIsInstance<RecordsEffect.ShareFile>()).isEmpty()
        // An outing this phone no longer knows: same.
        val gone = track(findDetail(keptFind("Jana", JANA_PUBLIC, key = "group:gone"))).also { track(it, it.state) }
        advanceUntilIdle()
        gone.onExport(FindExportFormat.KML, ExportTarget.SHARE, 500, false)
        advanceUntilIdle()
        assertThat(effects.filterIsInstance<RecordsEffect.ShareFile>()).isEmpty()
    }

    @Test fun findKeptFromAMemberWhoAllowedItCanBePublishedAndAnyoneCanSaveACopy() = test {
        val jana = track(findDetail(keptFind("Jana", JANA_PUBLIC))).also { track(it, it.state) }
        advanceUntilIdle()
        jana.onExport(FindExportFormat.GPX, ExportTarget.SHARE, 500, false)
        jana.onOpenUrl("https://zhava.example/map")
        advanceUntilIdle()
        assertThat(effects.filterIsInstance<RecordsEffect.ShareFile>()).hasSize(1)
        assertThat(effects.filterIsInstance<RecordsEffect.OpenUrl>()).hasSize(1)
        effects.clear()
        // Saving a copy to my own storage is not a public destination.
        val petr = track(findDetail(keptFind("Petr", PETR_PUBLIC))).also { track(it, it.state) }
        advanceUntilIdle()
        petr.onExport(FindExportFormat.GPX, ExportTarget.SAVE, 0, false)
        advanceUntilIdle()
        assertThat(effects.filterIsInstance<RecordsEffect.SaveFile>()).hasSize(1)
    }

    @Test fun ownFindsAreNeverGated() = test {
        val vm = track(findDetail(store.addFind(find(null).copy(isPrivate = false)))).also { track(it, it.state) }
        advanceUntilIdle()
        vm.onExport(FindExportFormat.GPX, ExportTarget.SHARE, 500, false)
        advanceUntilIdle()
        assertThat(effects.filterIsInstance<RecordsEffect.ShareFile>()).hasSize(1)
    }

    @Test fun findNoticeTellsWhoOwnsTheFind() = test {
        val jana = GroupShare.keptOrigin(OUTING, janaId)
        val petr = GroupShare.keptOrigin(OUTING, petrId)
        assertThat(GroupShare.findNotice(source, petr, "Petr", PETR_PUBLIC)!!.publicAllowed).isFalse()
        assertThat(GroupShare.findNotice(source, jana, "Jana", JANA_PUBLIC)!!.publicAllowed).isTrue()
        assertThat(GroupShare.findNotice(source, jana, "Jana", JANA_PUBLIC.uppercase())!!.publicAllowed).isTrue()
        assertThat(GroupShare.findNotice(source, "group:" + OUTING.uppercase() + ":" + janaId.uppercase(), "Jana", JANA_PUBLIC)!!.publicAllowed).isTrue()
        assertThat(GroupShare.findNotice(source, jana, "Jana", JANA_NO_POSITION)!!.publicAllowed).isTrue()
        assertThat(GroupShare.findNotice(source, jana, "Jana", JANA_GROUP)!!.publicAllowed).isFalse()
        // the owner is the find's, not whoever the label names
        assertThat(GroupShare.findNotice(source, jana, "Jana", PETR_PUBLIC)!!.publicAllowed).isFalse()
        assertThat(GroupShare.findNotice(source, jana, "Jana", null)!!.publicAllowed).isFalse()
        assertThat(GroupShare.findNotice(source, null, null, null)).isNull()
        assertThat(GroupShare.findNotice(source, "trip:abc", "Petr", PETR_PUBLIC)).isNull()
    }

    @Test fun aKeptCopyCountsOnlyWhileTheFindStillBelongsToTheMemberItWasKeptFrom() = test {
        // Kept from Petr; in the outing the uuid is Jana's (public, with her consent): someone else's find under that uuid never
        // makes the copy publishable (C2, defence in depth behind the core's contested-uuid rule).
        assertThat(GroupShare.findNotice(source, GroupShare.keptOrigin(OUTING, petrId), "Petr", JANA_PUBLIC)!!.publicAllowed).isFalse()
        assertThat(GroupShare.findNotice(source, GroupShare.keptOrigin(OUTING, janaId), "Jana", JANA_PUBLIC)!!.publicAllowed).isTrue()
    }

    @Test fun anOriginWithoutTheOwnerOrMalformedIsNeverPublishableAndNeverWaitsForTheGroup() = test {
        snapshotCalls = 0
        // kept before the owner was recorded, or the pseudonymised origin of a restored backup
        assertThat(GroupShare.findNotice(source, "group:$OUTING", "Jana", JANA_PUBLIC)!!.publicAllowed).isFalse()
        // hand-edited / damaged values never crash (X11)
        for (bad in listOf("group:", "group:o1", "group:zz:yy", "group:$OUTING:nothex", "group:$OUTING:$janaId:extra")) {
            assertThat(GroupShare.findNotice(source, bad, "Jana", JANA_PUBLIC)!!.publicAllowed).isFalse()
        }
        assertThat(snapshotCalls).isEqualTo(0)
        assertThat(CoreGroupShareSource({ null }).snapshot("not-an-outing-id")).isNull()
    }
}
