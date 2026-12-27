package app.fieldtick.readme.detectors

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val SCHEMA_DIR = "core/data/schemas/app.fieldtick.data.db.FieldTickDatabase"

/** The newest exported Room schema (numeric, not lexical, ordering of the `N.json` files). */
internal fun latestRoomSchema(ctx: DocsContext): Pair<Int, JsonObject> {
    val dir = ctx.file(SCHEMA_DIR)
    require(dir.isDirectory) { "Missing Room schema directory $SCHEMA_DIR" }
    val latest = dir.listFiles { f -> f.name.matches(Regex("\\d+\\.json")) }.orEmpty()
        .maxByOrNull { it.nameWithoutExtension.toInt() } ?: error("No Room schema JSON in $SCHEMA_DIR")
    val db = Json.parseToJsonElement(latest.readText()).jsonObject.getValue("database").jsonObject
    val version = db.getValue("version").jsonPrimitive.int
    require(version == latest.nameWithoutExtension.toInt()) { "${latest.name} declares version $version" }
    return version to db
}

/** Inline `v6` style marker for prose. */
internal object RoomVersionSection : Section {
    override val id = "room-version"
    override val files = listOf("PLAN.md")
    override val inline = true
    override fun render(ctx: DocsContext) = "v" + latestRoomSchema(ctx).first
}

/** docs/DATABASE.md: tables and columns of the newest schema. */
internal object RoomSchemaSection : Section {
    override val id = "room-schema"
    override val files = listOf("docs/DATABASE.md")
    override fun render(ctx: DocsContext): String {
        val (version, db) = latestRoomSchema(ctx)
        val entities = db.getValue("entities").jsonArray.map { it.jsonObject }.sortedBy { it.str("tableName") }
        return buildString {
            append("Schema **version $version** (`$SCHEMA_DIR/$version.json`), ${entities.size} tables. ")
            append("Generated from the exported Room schema; do not edit by hand. ")
            append("Run `./gradlew generateDocs` after a schema change.\n\n")
            for (entity in entities) {
                val keys = ((entity["primaryKey"] as? JsonObject)?.get("columnNames") as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
                append("### `").append(entity.str("tableName")).append("`\n\n")
                append("| Column | Type | Null | Key |\n|---|---|---|---|\n")
                for (f in entity.getValue("fields").jsonArray.map { it.jsonObject }) {
                    val name = f.str("columnName")
                    val notNull = (f["notNull"]?.jsonPrimitive?.boolean ?: false)
                    append("| `$name` | ${f.str("affinity")} | ${if (notNull) "no" else "yes"} | ${if (name in keys) "primary" else ""} |\n")
                }
                val indices = (entity["indices"] as? JsonArray).orEmpty().map { it.jsonObject }
                if (indices.isNotEmpty()) {
                    append("\nIndices: ")
                    append(indices.joinToString("; ") { i ->
                        val cols = i.getValue("columnNames").jsonArray.joinToString(", ") { c -> c.jsonPrimitive.content }
                        "`$cols`" + if (i["unique"]?.jsonPrimitive?.boolean == true) " (unique)" else ""
                    })
                    append('\n')
                }
                append('\n')
            }
        }
    }

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
}
