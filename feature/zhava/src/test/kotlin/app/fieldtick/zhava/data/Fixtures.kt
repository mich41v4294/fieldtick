package app.fieldtick.zhava.data

import app.fieldtick.community.data.*

import java.time.Instant

/** Sanitized offline fixtures under `src/test/resources/zhava/` (invented placeholder data). */
object Fixtures {
    fun text(name: String): String =
        requireNotNull(Fixtures::class.java.getResourceAsStream("/zhava/$name")) { "missing fixture $name" }
            .bufferedReader(Charsets.UTF_8).use { it.readText() }

    fun utc(iso: String): Long = Instant.parse(iso).toEpochMilli()
}
