package app.fieldtick.carapp

import android.content.Context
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
        hostValidator(applicationContext, debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)

    companion object {
        /**
         * Release builds accept only Google's car hosts, identified by package and signing-certificate digest: Android Auto
         * (`com.google.android.projection.gearhead`) and the Android Automotive OS template host
         * (`com.google.android.apps.automotive.templates.host`), plus, on automotive API 31+, hosts holding the
         * TEMPLATE_RENDERER system permission (the Builder's own rule). The list is the library's
         * `hosts_allowlist_sample`: despite the name, CarAppService.createHostValidator's reference documentation
         * (developer.android.com/reference/androidx/car/app/CarAppService#createHostValidator()) names it as the list of
         * "package names and signatures that should be allow-listed by default", and it follows Google's key rotations
         * with each Car App Library update, which a copied list would not. FieldTickCarAppServiceTest pins its content.
         * Debuggable builds allow every host, as the same documentation advises, so the Desktop Head Unit works.
         */
        internal fun hostValidator(context: Context, debuggable: Boolean): HostValidator =
            if (debuggable) {
                HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
            } else {
                HostValidator.Builder(context).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()
            }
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
