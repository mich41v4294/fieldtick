package app.fieldtick.wear.logic

import app.fieldtick.wearbridge.WatchAction

/**
 * Clickable ids of the tile's in-tile actions. A tap on such a clickable reloads the tile and the tile service
 * sees the id as `lastClickableId`. Each rendered layout carries a fresh nonce, so a later refresh that still
 * reports the same id (renderers may resend the last state) is recognised and not sent to the phone again.
 */
object TileClicks {
    const val OPEN = "open"
    private const val SEP = ':'

    /** Only these may be triggered from the tile. */
    val ALLOWED = setOf(WatchAction.MARK_FIND, WatchAction.ANNOUNCE)

    fun id(action: WatchAction, nonce: Long): String {
        require(action in ALLOWED) { "$action is not a tile action" }
        return "${action.name}$SEP$nonce"
    }

    /** The action behind a clickable id, or null for anything else (open, empty, unknown, tampered). */
    fun parse(id: String?): WatchAction? {
        if (id.isNullOrEmpty()) return null
        val i = id.indexOf(SEP)
        if (i <= 0 || id.substring(i + 1).toLongOrNull() == null) return null
        val action = WatchAction.entries.firstOrNull { it.name == id.substring(0, i) } ?: return null
        return action.takeIf { it in ALLOWED }
    }
}

/**
 * Remembers which clickable ids were already handled (last few), so one tap sends one action even if the
 * renderer repeats the request.
 */
class ClickDeduper(private val capacity: Int = 8) {
    private val seen = ArrayDeque<String>()

    /** @return true the first time [id] is offered. */
    @Synchronized
    fun firstTime(id: String): Boolean {
        if (id in seen) return false
        seen.addLast(id)
        while (seen.size > capacity) seen.removeFirst()
        return true
    }

    @Synchronized
    fun encode(): String = seen.joinToString(",")

    companion object {
        fun decode(s: String?, capacity: Int = 8): ClickDeduper = ClickDeduper(capacity).also { d ->
            s?.split(',')?.filter { it.isNotBlank() }?.takeLast(capacity)?.forEach { d.seen.addLast(it) }
        }
    }
}
