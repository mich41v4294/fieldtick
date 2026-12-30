package app.fieldtick.engine.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** A registered broadcast receiver. [close] unregisters it and is safe to call twice or after the system dropped it. */
class BroadcastRegistration internal constructor(
    private val context: Context,
    private val receiver: BroadcastReceiver,
    /** The sticky broadcast that matched at registration (a battery level, say), or null. */
    val sticky: Intent?,
) : AutoCloseable {
    override fun close() {
        runCatching { context.unregisterReceiver(receiver) }
    }
}

/**
 * Who sends the broadcast a receiver listens for. It decides the receiver flag, and on API < 33 that matters: androidx emulates
 * RECEIVER_NOT_EXPORTED there with an app-private signature permission, so a not-exported receiver never gets a system broadcast.
 */
enum class BroadcastSource {
    /** A protected OS broadcast (Bluetooth state/found/bond/ACL, USB attach, battery, screen...). Registered exported so the system can deliver it on every API level; safe, because other apps cannot send protected broadcasts. */
    System,

    /** The app's own broadcasts (a PendingIntent it fires itself, say). Not exported: other apps cannot send it. */
    App,

    /** A broadcast from another app that is not protected. Exported, so the receiver must validate what it gets. */
    External,
}

private fun BroadcastSource.flag(): Int = if (this == BroadcastSource.App) ContextCompat.RECEIVER_NOT_EXPORTED else ContextCompat.RECEIVER_EXPORTED

/** Registers [onReceive] for [filter] sent by [source] (see [BroadcastSource]). The caller closes the registration. */
fun Context.registerBroadcast(filter: IntentFilter, source: BroadcastSource, onReceive: (Intent) -> Unit): BroadcastRegistration {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = onReceive(intent)
    }
    return BroadcastRegistration(this, receiver, ContextCompat.registerReceiver(this, receiver, filter, source.flag()))
}

/** Runs [block] while [onReceive] listens for [filter], then unregisters (also when [block] throws or is cancelled). */
suspend fun <T> Context.withBroadcast(filter: IntentFilter, source: BroadcastSource, onReceive: (Intent) -> Unit, block: suspend () -> T): T =
    registerBroadcast(filter, source, onReceive).use { block() }

/** The broadcasts matching [filter] while the flow is collected (each intent is delivered, none dropped). */
fun Context.broadcastFlow(filter: IntentFilter, source: BroadcastSource): Flow<Intent> = callbackFlow {
    val registration = registerBroadcast(filter, source) { trySend(it) }
    awaitClose { registration.close() }
}
