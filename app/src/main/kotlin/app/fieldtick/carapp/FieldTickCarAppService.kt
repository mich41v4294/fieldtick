package app.fieldtick.carapp

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Android Auto entry (category IoT, templates only). The service runs inside the app process, next to the survey
 * foreground service, and reads the survey through [CarSurveyPorts] (the shared car session, no engine access).
 */
class FieldTickCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            // Debug builds only: the Desktop Head Unit and local hosts are not on the Google allowlist.
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()
        }

    override fun onCreateSession(): Session = FieldTickCarSession()

    override fun onCreateSession(sessionInfo: SessionInfo): Session = FieldTickCarSession()
}

class FieldTickCarSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        val port = CarSurveyPorts.get(carContext)
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                (port as? AutoCloseable)?.close()
            }
        })
        return MainCarScreen(carContext, port)
    }

    /** Launcher tap or a tapped car notification while the app is open: back to the home screen (and a fresh step budget). */
    override fun onNewIntent(intent: Intent) {
        runCatching { carContext.getCarService(ScreenManager::class.java).popToRoot() }
    }
}
