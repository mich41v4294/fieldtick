package app.fieldtick

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.Target
import app.fieldtick.wear.WearBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Process-wide singletons (a DI framework arrives once there is more to wire). */
class FieldTickApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val session by lazy { DeviceSession(this, appScope) }
    val wear by lazy { WearBridge(this) }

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
    }

    fun savedTarget(): Target? {
        val p = getSharedPreferences("device", Context.MODE_PRIVATE)
        if (p.getBoolean("sim", false)) return Target.Simulator
        val addr = p.getString("address", null) ?: return null
        return Target.Ble(addr, p.getString("name", addr)!!)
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
    }

    companion object {
        const val CHANNEL_LIVE = "live"
        const val CHANNEL_ALARM = "alarm"
    }
}

val Context.app: FieldTickApp get() = applicationContext as FieldTickApp
