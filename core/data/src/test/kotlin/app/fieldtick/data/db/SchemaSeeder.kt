package app.fieldtick.data.db

import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.common.truth.Truth.assertThat
import org.json.JSONObject
import java.io.File

/** Test helper: reads an exported schema JSON and fills every table it describes with deterministic rows. */
internal object SchemaSeeder {
    fun schemaFile(v: Int) = File("schemas/${FieldTickDatabase::class.java.name}/$v.json")

    class Col(val name: String, val affinity: String, val notNull: Boolean, val default: String?)
    class Fk(val table: String, val cols: List<String>, val refCols: List<String>)
    class Table(val name: String, val cols: List<Col>, val pk: List<String>, val fks: List<Fk>)

    fun load(v: Int): Map<String, Table> {
        val db = JSONObject(schemaFile(v).readText()).getJSONObject("database")
        assertThat(db.getInt("version")).isEqualTo(v)
        val out = LinkedHashMap<String, Table>()
        val entities = db.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val e = entities.getJSONObject(i)
            val fields = e.getJSONArray("fields")
            val cols = (0 until fields.length()).map {
                val f = fields.getJSONObject(it)
                Col(f.getString("columnName"), f.getString("affinity"), f.optBoolean("notNull"), if (f.has("defaultValue")) f.getString("defaultValue") else null)
            }
            val pkArr = e.getJSONObject("primaryKey").getJSONArray("columnNames")
            val fkArr = e.optJSONArray("foreignKeys")
            val fks = if (fkArr == null) emptyList() else (0 until fkArr.length()).map {
                val f = fkArr.getJSONObject(it)
                fun list(k: String) = f.getJSONArray(k).let { a -> (0 until a.length()).map(a::getString) }
                Fk(f.getString("table"), list("columns"), list("referencedColumns"))
            }
            out[e.getString("tableName")] = Table(e.getString("tableName"), cols, (0 until pkArr.length()).map(pkArr::getString), fks)
        }
        return out
    }

    fun q(n: String) = "`$n`"

    /** Deterministic value of a column in row [i]; foreign keys reuse the parent's value for the same row index. */
    fun value(schema: Map<String, Table>, t: Table, c: Col, i: Int): Any? {
        val fk = t.fks.firstOrNull { c.name in it.cols }
        if (fk != null) {
            val parent = schema.getValue(fk.table)
            val pc = parent.cols.first { it.name == fk.refCols[fk.cols.indexOf(c.name)] }
            return value(schema, parent, pc, i)
        }
        if (!c.notNull && c.name !in t.pk && i % 3 == 2) return null
        val col = t.cols.indexOf(c)
        return when (c.affinity) {
            "INTEGER" -> (i + 1).toLong()
            "REAL" -> (i + 1) * 1.5 + col * 0.25
            "BLOB" -> ByteArray(8 + i) { (it * 7 + i + col).toByte() }
            else -> "${t.name}.${c.name}.$i"
        }
    }

    fun order(schema: Map<String, Table>): List<Table> {
        val done = LinkedHashSet<String>()
        fun visit(t: Table) {
            if (t.name in done) return
            t.fks.forEach { visit(schema.getValue(it.table)) }
            done += t.name
        }
        schema.values.forEach(::visit)
        return done.map(schema::getValue)
    }

    fun seed(db: SupportSQLiteDatabase, schema: Map<String, Table>, rows: Int = 3) {
        for (t in order(schema)) {
            val names = t.cols.joinToString(",") { q(it.name) }
            val marks = t.cols.joinToString(",") { "?" }
            for (i in 0 until rows) {
                db.execSQL("INSERT INTO ${q(t.name)} ($names) VALUES ($marks)", t.cols.map { value(schema, t, it, i) }.toTypedArray())
            }
        }
    }

}
