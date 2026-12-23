package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmLevel

/**
 * One alarm seen by the watch. [wallMs] is when the watch received/raised it (AlarmMessage has no
 * timestamp). [local] = raised by the watch itself (phone silent), not relayed by the phone.
 */
data class AlarmEvent(
    val level: AlarmLevel,
    val text: String,
    val wallMs: Long,
    val local: Boolean = false,
    /** How many identical consecutive alarms were collapsed into this entry. */
    val count: Int = 1,
)

/**
 * Bounded newest-first alarm history. Identical consecutive alarms (same level and text within
 * [collapseMs]) are collapsed into one entry with a count so a flapping link can't flush the list.
 */
class AlarmHistory(val capacity: Int = 20, val collapseMs: Long = 60_000) {
    private val items = ArrayDeque<AlarmEvent>()

    val events: List<AlarmEvent> get() = items.toList()

    fun add(e: AlarmEvent): List<AlarmEvent> {
        val head = items.firstOrNull()
        if (head != null && head.level == e.level && head.text == e.text && head.local == e.local &&
            e.wallMs - head.wallMs in 0..collapseMs
        ) {
            items[0] = head.copy(wallMs = e.wallMs, count = head.count + 1)
        } else {
            items.addFirst(e)
            while (items.size > capacity) items.removeLast()
        }
        return events
    }

    fun clear() = items.clear()

    /** Compact line format for SharedPreferences: `level|wallMs|local|count|text` per line. */
    fun encode(): String = items.joinToString("\n") { e ->
        listOf(e.level.ordinal, e.wallMs, if (e.local) 1 else 0, e.count, e.text.replace('\n', ' ').replace('\r', ' ')).joinToString("|")
    }

    companion object {
        fun decode(s: String?, capacity: Int = 20, collapseMs: Long = 60_000): AlarmHistory {
            val h = AlarmHistory(capacity, collapseMs)
            s?.lineSequence()?.forEach { line ->
                val p = line.split('|', limit = 5)
                if (p.size < 5) return@forEach
                val level = p[0].toIntOrNull()?.let { AlarmLevel.entries.getOrNull(it) } ?: return@forEach
                val wall = p[1].toLongOrNull() ?: return@forEach
                val count = p[3].toIntOrNull() ?: 1
                if (h.items.size < capacity) h.items.addLast(AlarmEvent(level, p[4], wall, p[2] == "1", count))
            }
            return h
        }
    }
}
