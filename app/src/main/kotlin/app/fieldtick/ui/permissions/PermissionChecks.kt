package app.fieldtick.ui.permissions

import android.content.Context
import android.content.pm.PackageManager

/** True when this app holds the runtime [permission] right now (the one place that compares with `PERMISSION_GRANTED`). */
fun Context.isGranted(permission: String): Boolean = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
