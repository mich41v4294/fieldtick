package app.fieldtick.engine.android

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import app.fieldtick.engine.PhoneBattery
import app.fieldtick.engine.PhoneBatteryPort
import app.fieldtick.android.BroadcastSource
import app.fieldtick.android.registerBroadcast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Phone battery from the sticky ACTION_BATTERY_CHANGED broadcast (registered for the process lifetime). */
class PhoneBatteryMonitor(context: Context) : PhoneBatteryPort {
    private val _battery = MutableStateFlow<PhoneBattery?>(null)
    override val battery: StateFlow<PhoneBattery?> = _battery.asStateFlow()

    init {
        val registration = context.applicationContext.registerBroadcast(IntentFilter(Intent.ACTION_BATTERY_CHANGED), BroadcastSource.System) { intent ->
            parse(intent)?.let { _battery.value = it }
        }
        registration.sticky?.let { parse(it) }?.let { _battery.value = it }
    }

    companion object {
        fun parse(i: Intent): PhoneBattery? {
            val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level < 0 || scale <= 0) return null
            val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            val charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            return PhoneBattery((level * 100 / scale).coerceIn(0, 100), charging)
        }
    }
}
