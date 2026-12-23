package app.fieldtick

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import app.fieldtick.map.FieldTickMaps
import app.fieldtick.session.Target
import kotlinx.coroutines.launch

/** Application: notification channels, process-wide [graph], data start-up housekeeping. */
class FieldTickApp : Application() {
    val graph by lazy { AppGraph(this) }

    /** Compatibility accessors (older call sites). */
    val appScope get() = graph.appScope
    val session get() = graph.session
    val wear get() = graph.wear

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_LIVE, "Live reading", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Ongoing survey with the current dose rate"
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALARM, "Alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Radiation and connection alarms"
                enableVibration(true)
            },
        )
        // Close sessions left open by a crash, clean transient files — before any survey records.
        graph.appScope.launch {
            runCatching { graph.data.onAppStart() }.onFailure { Log.e(TAG, "data start-up failed", it) }
        }
        runCatching { FieldTickMaps.init(this, FieldTickMaps.defaultUserAgent(this)) }
            .onFailure { Log.e(TAG, "map init failed", it) }
        // Reconnect immediately when Bluetooth comes back (instead of waiting out the backoff).
        registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                        BluetoothAdapter.STATE_ON -> if (graph.engine.isRunning) graph.engine.onBluetoothStateChanged(true)
                        BluetoothAdapter.STATE_OFF -> if (graph.engine.isRunning) graph.engine.onBluetoothStateChanged(false)
                    }
                }
            },
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
        )
    }

    fun savedTarget(): Target? {
        val p = getSharedPreferences("device", Context.MODE_PRIVATE)
        if (p.getBoolean("sim", false)) return Target.Simulator
        val addr = p.getString("address", null) ?: return null
        return Target.Ble(addr, p.getString("name", addr) ?: addr)
    }

    /** False after "Release detector": don't grab the detector again just because the app opened. */
    var autoResume: Boolean
        get() = getSharedPreferences("device", Context.MODE_PRIVATE).getBoolean("autoResume", false)
        set(v) = getSharedPreferences("device", Context.MODE_PRIVATE).edit().putBoolean("autoResume", v).apply()

    fun saveTarget(t: Target) {
        getSharedPreferences("device", Context.MODE_PRIVATE).edit().apply {
            when (t) {
                is Target.Ble -> putBoolean("sim", false).putString("address", t.address).putString("name", t.name)
                Target.Simulator -> putBoolean("sim", true)
            }
        }.apply()
        if (t is Target.Ble) graph.appScope.launch { runCatching { graph.data.settings.rememberDevice(t.address, t.name) } }
    }

    companion object {
        private const val TAG = "FieldTick"
        const val CHANNEL_LIVE = "live"
        const val CHANNEL_ALARM = "alarm"
    }
}

val Context.app: FieldTickApp get() = applicationContext as FieldTickApp
