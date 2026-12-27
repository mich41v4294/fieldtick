package app.fieldtick.terrain

import app.fieldtick.model.terrain.DemGrid
import app.fieldtick.model.terrain.TerrainInfo
import app.fieldtick.model.terrain.TerrainKind
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * The elevation of an area kept on the device (one file per area key, written atomically), so a plan made at home works
 * without signal in the field. Lives in the app's private files directory, not the cache directory: the system may clear a
 * cache before the field day. Derived data, safe to delete; it is not part of a backup.
 */
class DemCache(private val dir: File) {
    data class Entry(val grid: DemGrid, val info: TerrainInfo)

    private fun file(key: String) = File(dir, sanitize(key) + EXT)

    fun has(key: String): Boolean = file(key).isFile

    fun load(key: String): Entry? {
        val f = file(key)
        if (!f.isFile) return null
        return try {
            read(f.readBytes())
        } catch (_: Exception) {
            f.delete()
            null
        }
    }

    fun save(key: String, entry: Entry) {
        dir.mkdirs()
        val f = file(key)
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeBytes(write(entry))
        if (!tmp.renameTo(f)) {
            f.delete()
            if (!tmp.renameTo(f)) { tmp.delete(); throw java.io.IOException("cannot store elevation") }
        }
    }

    fun delete(key: String) { file(key).delete() }

    /**
     * Removes the oldest files until at most [maxBytes] remain. Returns the bytes freed. Files of [keep] keys (offline
     * packs) are never removed, so a pack made for use without signal is not evicted by later fetches.
     */
    fun trim(maxBytes: Long, keep: Set<String> = emptySet()): Long {
        val kept = keep.map { sanitize(it) + EXT }.toSet()
        val files = dir.listFiles { x -> x.name.endsWith(EXT) }?.sortedBy { it.lastModified() } ?: return 0
        var total = files.sumOf { it.length() }
        var freed = 0L
        for (f in files) {
            if (total <= maxBytes) break
            if (f.name in kept) continue
            val s = f.length()
            if (f.delete()) { total -= s; freed += s }
        }
        return freed
    }

    /** Size of the stored copy of [key], 0 when there is none. */
    fun sizeOf(key: String): Long = file(key).takeIf { it.isFile }?.length() ?: 0

    fun totalBytes(): Long = dir.listFiles { x -> x.name.endsWith(EXT) }?.sumOf { it.length() } ?: 0

    private fun write(e: Entry): ByteArray {
        val g = e.grid
        val bo = ByteArrayOutputStream()
        val out = DataOutputStream(bo)
        out.writeInt(MAGIC)
        out.writeUTF(e.info.sourceId); out.writeUTF(e.info.label); out.writeDouble(e.info.resolutionM)
        out.writeByte(e.info.kind.ordinal); out.writeUTF(e.info.attribution)
        out.writeDouble(g.south); out.writeDouble(g.west); out.writeDouble(g.dLat); out.writeDouble(g.dLon)
        out.writeInt(g.rows); out.writeInt(g.cols)
        val raw = ByteBuffer.allocate(g.z.size * 4)
        for (v in g.z) raw.putFloat(v)
        val def = Deflater(6)
        def.setInput(raw.array())
        def.finish()
        val buf = ByteArray(8192)
        val z = ByteArrayOutputStream()
        while (!def.finished()) z.write(buf, 0, def.deflate(buf))
        def.end()
        out.writeInt(z.size())
        out.write(z.toByteArray())
        out.flush()
        return bo.toByteArray()
    }

    private fun read(b: ByteArray): Entry? {
        val inp = DataInputStream(b.inputStream())
        if (inp.readInt() != MAGIC) return null
        val id = inp.readUTF(); val label = inp.readUTF(); val res = inp.readDouble()
        val kind = TerrainKind.entries.getOrNull(inp.readByte().toInt()) ?: return null
        val attr = inp.readUTF()
        val south = inp.readDouble(); val west = inp.readDouble(); val dLat = inp.readDouble(); val dLon = inp.readDouble()
        val rows = inp.readInt(); val cols = inp.readInt()
        if (rows !in 2..DemGrid.MAX_CELLS_PER_SIDE || cols !in 2..DemGrid.MAX_CELLS_PER_SIDE) return null
        val n = inp.readInt()
        val zb = ByteArray(n)
        inp.readFully(zb)
        val inf = Inflater()
        inf.setInput(zb)
        val raw = ByteArray(rows * cols * 4)
        var got = 0
        while (got < raw.size && !inf.finished()) {
            val k = inf.inflate(raw, got, raw.size - got)
            if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break
            got += k
        }
        inf.end()
        if (got < raw.size) return null
        val bb = ByteBuffer.wrap(raw)
        val z = FloatArray(rows * cols) { bb.getFloat() }
        return Entry(DemGrid(south, west, dLat, dLon, rows, cols, z), TerrainInfo(id, label, res, kind, attr))
    }

    companion object {
        private const val MAGIC = 0x46544431 // "FTD1"
        private const val EXT = ".dem"
        fun sanitize(key: String): String = key.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("").take(80)
    }
}
