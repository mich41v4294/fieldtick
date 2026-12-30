package app.fieldtick.detector

import app.fieldtick.model.coroutines.runCatchingCancellable

/**
 * For optional handshake steps (a degraded result is acceptable): returns null on an ordinary failure, but never
 * swallows cancellation or a lost link, which must end the handshake (otherwise a half-dead link is reported as
 * connected and drops right after). Errors (out of memory, ...) are not "degraded" either and propagate.
 *
 * The one place that decides what must not be swallowed; drivers do not keep their own copy.
 */
suspend inline fun <T : Any> bestEffort(block: () -> T?): T? =
    runCatchingCancellable(block)
        .onFailure { if (it !is Exception || it is DetectorLinkLostException) throw it }
        .getOrNull()
