package app.fieldtick.capture

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** A redacted capture kept on the phone until the user sends it ("Save for later"). */
data class StashedCapture(
    val id: String,
    val title: String,
    val transport: CaptureTransport,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    /** When the "send it or lose it" reminder is due. */
    val reminderAtMs: Long,
    val reminded: Boolean,
    val sizeBytes: Long,
    val file: File,
    /** Display facts for the later hand-off (firmware, capabilities, ...). Never identifiers: the ZIP is already redacted. */
    val facts: Map<String, String> = emptyMap(),
)

/** The UI posts the reminder (notification/alarm); the stash only says when and for what. */
interface CaptureReminderHook {
    fun schedule(captureId: String, atMs: Long, title: String)
    fun cancel(captureId: String)
}

/**
 * Offline path of the request flow: the reviewed (already redacted) ZIP is stored in app-private storage for
 * [retentionDays] days, then deleted. The ZIP is stored exactly as it was reviewed, so nothing the user did not see
 * is ever kept. Files: `<id>.zip` and `<id>.json` (metadata).
 */
class CaptureStash(
    private val dir: File,
    private val nowMs: () -> Long = System::currentTimeMillis,
    val retentionDays: Int = 30,
    val reminderLeadDays: Int = 5,
    private val reminders: CaptureReminderHook? = null,
    private val newId: () -> String = { UUID.randomUUID().toString().replace("-", "").take(16) },
) {
    init { require(retentionDays > reminderLeadDays && reminderLeadDays >= 0) }

    fun save(zip: ByteArray, title: String, transport: CaptureTransport, facts: Map<String, String> = emptyMap()): StashedCapture {
        return save(zip.inputStream(), title, transport, facts)
    }

    /** Streams [zip] into the stash (the caller closes nothing; the stream is closed here). */
    fun save(zip: java.io.InputStream, title: String, transport: CaptureTransport, facts: Map<String, String> = emptyMap()): StashedCapture {
        dir.mkdirs()
        val now = nowMs()
        val id = newId()
        val expires = now + TimeUnit.DAYS.toMillis(retentionDays.toLong())
        val remind = expires - TimeUnit.DAYS.toMillis(reminderLeadDays.toLong())
        val safeTitle = title.trim().take(80).ifEmpty { "Detector capture" }
        val target = File(dir, "$id.zip")
        zip.use { input -> target.outputStream().use { input.copyTo(it) } }
        File(dir, "$id.json").writeText(
            buildJsonObject {
                put("title", safeTitle); put("transport", transport.id)
                put("createdAtMs", now); put("expiresAtMs", expires); put("reminderAtMs", remind); put("reminded", false)
                if (facts.isNotEmpty()) put("facts", buildJsonObject { facts.forEach { (k, v) -> put(k, v) } })
            }.toString(),
        )
        reminders?.schedule(id, remind, safeTitle)
        return StashedCapture(id, safeTitle, transport, now, expires, remind, false, target.length(), target, facts)
    }

    /** Stored captures, newest first. Expired ones are deleted first. */
    fun list(): List<StashedCapture> {
        purgeExpired()
        return all().sortedByDescending { it.createdAtMs }
    }

    fun get(id: String): StashedCapture? = list().firstOrNull { it.id == id }

    fun delete(id: String) {
        if (!id.all { it.isLetterOrDigit() }) return
        File(dir, "$id.zip").delete()
        File(dir, "$id.json").delete()
        reminders?.cancel(id)
    }

    /** Deletes captures past their expiry; returns how many. */
    fun purgeExpired(): Int {
        val now = nowMs()
        val expired = all().filter { it.expiresAtMs <= now }
        expired.forEach { delete(it.id) }
        // Orphans (a zip without metadata, e.g. after a crash) are removed too — but not one written right now: save()
        // streams the zip before it writes the metadata, and a list from another thread (reminder worker, the request
        // screen) would otherwise delete a capture while it is being saved. File times are wall-clock, hence the real clock.
        val wallNow = System.currentTimeMillis()
        dir.listFiles()?.filter {
            it.extension == "zip" && !File(dir, it.nameWithoutExtension + ".json").exists() && wallNow - it.lastModified() > ORPHAN_GRACE_MS
        }?.forEach { it.delete() }
        return expired.size
    }

    /** Captures whose reminder time has come and that were not reminded yet. */
    fun remindersDue(): List<StashedCapture> {
        val now = nowMs()
        return list().filter { !it.reminded && it.reminderAtMs <= now }
    }

    fun markReminded(id: String) {
        val meta = File(dir, "$id.json").takeIf { it.exists() } ?: return
        val o = runCatching { Json.parseToJsonElement(meta.readText()).jsonObject }.getOrNull() ?: return
        meta.writeText(buildJsonObject { o.forEach { (k, v) -> if (k != "reminded") put(k, v) }; put("reminded", true) }.toString())
    }

    private fun all(): List<StashedCapture> = dir.listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull { meta ->
        val id = meta.nameWithoutExtension
        val zip = File(dir, "$id.zip")
        if (!zip.exists()) { meta.delete(); return@mapNotNull null }
        runCatching {
            val o = Json.parseToJsonElement(meta.readText()).jsonObject
            StashedCapture(
                id = id,
                title = o["title"]!!.jsonPrimitive.content,
                transport = CaptureTransport.fromId(o["transport"]!!.jsonPrimitive.content) ?: CaptureTransport.BLE,
                createdAtMs = o["createdAtMs"]!!.jsonPrimitive.content.toLong(),
                expiresAtMs = o["expiresAtMs"]!!.jsonPrimitive.content.toLong(),
                reminderAtMs = o["reminderAtMs"]!!.jsonPrimitive.content.toLong(),
                reminded = o["reminded"]?.jsonPrimitive?.content == "true",
                sizeBytes = zip.length(),
                file = zip,
                facts = (o["facts"] as? kotlinx.serialization.json.JsonObject)?.mapValues { it.value.jsonPrimitive.content }.orEmpty(),
            )
        }.getOrNull()
    }

    private companion object {
        /** A zip without metadata younger than this may still be being saved. */
        const val ORPHAN_GRACE_MS = 10 * 60_000L
    }
}
