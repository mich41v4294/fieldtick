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
 * Registers [onReceive] for [filter]. [exported] says whether other apps may send the broadcast: false for the app's own
 * (and the protected system broadcasts, which are delivered either way), true where the system broadcast needs it (Bluetooth
 * found/bond state, USB). The caller closes the registration.
 */
fun Context.registerBroadcast(filter: IntentFilter, exported: Boolean = false, onReceive: (Intent) -> Unit): BroadcastRegistration {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = onReceive(intent)
    }
    val flag = if (exported) ContextCompat.RECEIVER_EXPORTED else ContextCompat.RECEIVER_NOT_EXPORTED
    return BroadcastRegistration(this, receiver, ContextCompat.registerReceiver(this, receiver, filter, flag))
}

/** Runs [block] while [onReceive] listens for [filter], then unregisters (also when [block] throws or is cancelled). */
suspend fun <T> Context.withBroadcast(filter: IntentFilter, exported: Boolean = false, onReceive: (Intent) -> Unit, block: suspend () -> T): T =
    registerBroadcast(filter, exported, onReceive).use { block() }

/** The broadcasts matching [filter] while the flow is collected (conflated to the collector's pace is not applied: each intent is delivered). */
fun Context.broadcastFlow(filter: IntentFilter, exported: Boolean = false): Flow<Intent> = callbackFlow {
    val registration = registerBroadcast(filter, exported) { trySend(it) }
    awaitClose { registration.close() }
}
