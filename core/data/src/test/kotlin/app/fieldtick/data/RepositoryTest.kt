package app.fieldtick.data

import app.fieldtick.data.db.visibility
import app.fieldtick.data.db.DaoTest
import app.fieldtick.data.db.Find
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RepositoryTest {
    private val g = TestGraph()

    @After fun tearDown() = g.close()

    @Test fun findPhotosAddRemoveAndDeleteCleanup() = runBlocking<Unit> {
        val p1 = g.photo()
        val p2 = g.photo()
        val id = g.finds.create(Find(wallMs = T0, name = "Uraninite?", peakDoseRate = 3.2))
        assertThat(g.finds.addPhoto(id, p1)).isTrue()
        assertThat(g.finds.addPhoto(id, p2)).isTrue()
        assertThat(g.finds.addPhoto(id, p2)).isTrue() // idempotent
        val f = g.finds.get(id)!!
        assertThat(f.photoPaths).containsExactly(p1.name, p2.name).inOrder()
        assertThat(g.finds.photoFiles(f)).containsExactly(p1, p2)

        g.finds.removePhoto(id, p1.name)
        assertThat(p1.exists()).isFalse()
        assertThat(g.finds.get(id)!!.photoPaths).containsExactly(p2.name)

        assertThat(g.finds.delete(id)).isTrue()
        assertThat(p2.exists()).isFalse()
        assertThat(g.finds.get(id)).isNull()
        assertThat(g.finds.delete(id)).isFalse()
    }

    /** Safety net: rows inserted (or updated) through the repositories never keep a blank deviceKey. */
    @Test fun blankDeviceKeyIsStoredAsTheSerial() = runBlocking<Unit> {
        val rec = g.sessions.startSession("RC-110-1", "RC-110", "4.15")
        val s = g.sessions.getSession(rec.sessionId)!!
        assertThat(s.deviceKey).isEqualTo("RC-110-1")
        assertThat(s.deviceDriver).isEqualTo("radiacode")
        assertThat(s.firmwareBuild).isNull()
        rec.finish()

        val rec2 = g.sessions.startSession(
            "SC-1", "ScintiCore", "1.0", deviceDriver = "scinticore", deviceKey = "scinticore:SC-1", firmwareBuild = "b42",
        )
        val s2 = g.sessions.getSession(rec2.sessionId)!!
        assertThat(s2.deviceKey).isEqualTo("scinticore:SC-1")
        assertThat(s2.deviceDriver).isEqualTo("scinticore")
        assertThat(s2.firmwareBuild).isEqualTo("b42")
        assertThat(s2.deviceSerial).isEqualTo("SC-1")
        rec2.finish()

        val rock = DaoTest.rock(score = 1.0)
        val rid = g.rocks.save(rock)
        assertThat(g.rocks.get(rid)!!.deviceKey).isEqualTo("RC-110-1")
        // An update with the caller's pre-save object (key still blank) must not wipe the stored key.
        g.rocks.update(rock.copy(id = rid, spectrumId = 7))
        assertThat(g.rocks.get(rid)!!.deviceKey).isEqualTo("RC-110-1")
        assertThat(g.rocks.get(rid)!!.spectrumId).isEqualTo(7)

        val sid = g.spectra.save(DaoTest.spectrum(LongArray(16) { 1 }, isBackground = true, serial = "RC-110-1"))
        assertThat(g.spectra.get(sid)!!.deviceKey).isEqualTo("RC-110-1")
        assertThat(g.spectra.latestBackground("RC-110-1")!!.id).isEqualTo(sid)
        val other = g.spectra.save(
            DaoTest.spectrum(LongArray(16) { 1 }, isBackground = true, serial = "RC-110-1").copy(deviceDriver = "x", deviceKey = "x:RC-110-1"),
        )
        assertThat(g.spectra.get(other)!!.deviceKey).isEqualTo("x:RC-110-1")
        assertThat(g.spectra.latestBackground("RC-110-1")!!.id).isEqualTo(sid)
        assertThat(g.spectra.setOnlyBackground(other)).isTrue()
        assertThat(g.spectra.get(sid)!!.isBackground).isTrue()
        assertThat(g.spectra.setOnlyBackground(-1)).isFalse()
    }

    @Test fun addPhotoRejectsForeignFiles() = runBlocking<Unit> {
        val id = g.finds.create(Find(wallMs = T0))
        val outside = java.io.File(g.context.cacheDir, "x.jpg").apply { writeText("x") }
        val r = runCatching { g.finds.addPhoto(id, outside) }
        assertThat(r.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test fun deletingFindDeletesLinkedRockAndSpectrum() = runBlocking<Unit> {
        val fid = g.finds.create(Find(wallMs = T0))
        val rid = g.rocks.save(DaoTest.rock(findId = fid, score = 9.0))
        val sid = g.spectra.save(DaoTest.spectrum(LongArray(16) { 1 }).copy(findId = fid))
        val f = g.finds.get(fid)!!
        assertThat(f.rockMeasurementId).isEqualTo(rid)
        assertThat(f.spectrumId).isEqualTo(sid)
        assertThat(g.finds.observeFind(fid).first()!!.rock!!.id).isEqualTo(rid)
        g.finds.delete(fid)
        assertThat(g.rocks.get(rid)).isNull()
        assertThat(g.spectra.get(sid)).isNull()
    }

    @Test fun deletingRockOrSpectrumUnlinksFind() = runBlocking<Unit> {
        val fid = g.finds.create(Find(wallMs = T0))
        val rid = g.rocks.save(DaoTest.rock(findId = fid, score = 9.0))
        val sid = g.spectra.save(DaoTest.spectrum(LongArray(16)).copy(findId = fid))
        assertThat(g.rocks.delete(rid)).isTrue()
        assertThat(g.spectra.delete(sid)).isTrue()
        val f = g.finds.get(fid)!!
        assertThat(f.rockMeasurementId).isNull()
        assertThat(f.spectrumId).isNull()
    }

    @Test fun spectraListSortsByEndTime() = runBlocking<Unit> {
        // A long accumulation started first but finished last: the list (and the UI's "saved at") follow the end.
        val long = g.spectra.save(DaoTest.spectrum(LongArray(8)).copy(startWallMs = T0, endWallMs = T0 + 3_600_000, name = "long"))
        val short = g.spectra.save(DaoTest.spectrum(LongArray(8)).copy(startWallMs = T0 + 600_000, endWallMs = T0 + 660_000, name = "short"))
        assertThat(g.spectra.observeList().first().map { it.id }).containsExactly(long, short).inOrder()
    }

    @Test fun attachRockToFind() = runBlocking<Unit> {
        val fid = g.finds.create(Find(wallMs = T0))
        val rid = g.rocks.save(DaoTest.rock(score = 1.0))
        g.rocks.attachToFind(rid, fid)
        assertThat(g.finds.get(fid)!!.rockMeasurementId).isEqualTo(rid)
        assertThat(g.rocks.observeForFind(fid).first().single().id).isEqualTo(rid)
        assertThat(g.finds.observeFinds(FindSort.SCORE).first().single().rock!!.id).isEqualTo(rid)
    }

    @Test fun deleteSessionKeepsOrDeletesFinds() = runBlocking<Unit> {
        val rec = g.sessions.startSession("s", "RC-110", "4.15")
        rec.append(sample(0.0), null)
        rec.finish()
        val photo = g.photo()
        val keep = g.finds.create(Find(sessionId = rec.sessionId, wallMs = T0, photoPaths = listOf(photo.name)))
        assertThat(g.sessions.delete(rec.sessionId, deleteFinds = false)).isTrue()
        assertThat(g.finds.get(keep)!!.sessionId).isNull()
        assertThat(photo.exists()).isTrue()

        val rec2 = g.sessions.startSession("s", "RC-110", "4.15")
        rec2.finish()
        val photo2 = g.photo()
        val gone = g.finds.create(Find(sessionId = rec2.sessionId, wallMs = T0, photoPaths = listOf(photo2.name)))
        g.sessions.delete(rec2.sessionId, deleteFinds = true)
        assertThat(g.finds.get(gone)).isNull()
        assertThat(photo2.exists()).isFalse()
        assertThat(g.sessions.getSession(rec2.sessionId)).isNull()
    }

    @Test fun activeSessionCannotBeDeleted() = runBlocking<Unit> {
        val rec = g.sessions.startSession("s", "RC-110", "4.15")
        assertThat(g.sessions.delete(rec.sessionId)).isFalse()
        rec.finish()
        assertThat(g.sessions.delete(rec.sessionId)).isTrue()
    }

    @Test fun findMutators() = runBlocking<Unit> {
        val id = g.finds.create(Find(wallMs = T0))
        g.finds.rename(id, "Pitchblende", "dump 3")
        g.finds.setPrivate(id, false)
        g.now = T0 + 42
        g.finds.markShared(id)
        val f = g.finds.get(id)!!
        assertThat(f.name).isEqualTo("Pitchblende")
        assertThat(f.note).isEqualTo("dump 3")
        assertThat(f.isPrivate).isFalse()
        assertThat(f.sharedAt).isEqualTo(T0 + 42)
    }

    @Test fun findVisibilityLevelsKeepIsPrivateInSync() = runBlocking<Unit> {
        val id = g.finds.create(Find(wallMs = T0))
        assertThat(g.finds.get(id)!!.visibility).isEqualTo(app.fieldtick.data.db.FindVisibility.PRIVATE)
        g.finds.setVisibility(id, app.fieldtick.data.db.FindVisibility.GROUP)
        g.finds.get(id)!!.let {
            assertThat(it.visibility).isEqualTo(app.fieldtick.data.db.FindVisibility.GROUP)
            assertThat(it.isPrivate).isTrue() // a group find is never published
        }
        g.finds.setVisibility(id, app.fieldtick.data.db.FindVisibility.PUBLIC)
        g.finds.get(id)!!.let { assertThat(it.isPrivate).isFalse(); assertThat(it.shareWithGroup).isFalse() }
        g.finds.setPrivate(id, true) // legacy toggle: back to Private, not Group
        assertThat(g.finds.get(id)!!.visibility).isEqualTo(app.fieldtick.data.db.FindVisibility.PRIVATE)
        val other = g.finds.create(Find(wallMs = T0 + 1))
        g.finds.setVisibility(listOf(id, other), app.fieldtick.data.db.FindVisibility.GROUP)
        assertThat(g.finds.get(other)!!.visibility).isEqualTo(app.fieldtick.data.db.FindVisibility.GROUP)
    }

    @Test fun orphanPhotoCleanup() = runBlocking<Unit> {
        val kept = g.photo()
        val orphan = g.photo()
        g.finds.create(Find(wallMs = T0, photoPaths = listOf(kept.name)))
        orphan.setLastModified(System.currentTimeMillis() - 2 * 3_600_000)
        kept.setLastModified(System.currentTimeMillis() - 2 * 3_600_000)
        val fresh = g.photo() // too new to be considered orphaned
        assertThat(g.finds.cleanupOrphanPhotos()).isEqualTo(1)
        assertThat(orphan.exists()).isFalse()
        assertThat(kept.exists()).isTrue()
        assertThat(fresh.exists()).isTrue()
    }

    @Test fun reattachingRockMovesLinkAndOldFindDeletionKeepsIt() = runBlocking<Unit> {
        val a = g.finds.create(Find(wallMs = T0, name = "a"))
        val b = g.finds.create(Find(wallMs = T0 + 1, name = "b"))
        val rid = g.rocks.save(DaoTest.rock(findId = a, score = 5.0))
        g.rocks.attachToFind(rid, b)
        assertThat(g.finds.get(a)!!.rockMeasurementId).isNull()
        assertThat(g.finds.get(b)!!.rockMeasurementId).isEqualTo(rid)
        assertThat(g.finds.observeFinds(FindSort.SCORE).first().count { it.rock != null }).isEqualTo(1)
        g.finds.delete(a)
        assertThat(g.rocks.get(rid)).isNotNull()
    }

    @Test fun deletingFindKeepsSpectrumOwnedByAnotherFind() = runBlocking<Unit> {
        val a = g.finds.create(Find(wallMs = T0))
        val b = g.finds.create(Find(wallMs = T0 + 1))
        val sid = g.spectra.save(DaoTest.spectrum(LongArray(8)).copy(findId = b))
        // stale link on a pointing at b's spectrum (e.g. legacy data)
        g.db.findDao().setSpectrumLink(a, sid)
        g.finds.delete(a)
        assertThat(g.spectra.get(sid)).isNotNull()
    }
}
