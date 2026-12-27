package app.fieldtick.ui.share

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import app.fieldtick.MainActivity

/**
 * The system share sheet for something FieldTick itself sends out. Our own import activity (the
 * "Import into FieldTick" target registered for incoming shares) is excluded: offering it as a destination for
 * our own export is a dead end that only confuses.
 */
object ShareChooser {
    fun create(context: Context, send: Intent, title: CharSequence? = null, onChosen: IntentSender? = null): Intent {
        val chooser = if (onChosen != null) Intent.createChooser(send, title, onChosen) else Intent.createChooser(send, title)
        return chooser
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, excluded(context))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** Our own components that must not appear as a share target. */
    fun excluded(context: Context): Array<ComponentName> = arrayOf(ComponentName(context, MainActivity::class.java))
}
