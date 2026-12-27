package app.fieldtick.detector

import kotlinx.coroutines.CancellationException

/**
 * For optional handshake steps (a degraded result is acceptable): returns null on an ordinary failure, but never
 * swallows cancellation or a lost link, which must end the handshake (otherwise a half-dead link is reported as
 * connected and drops right after).
 */
suspend inline fun <T : Any> bestEffort(block: () -> T?): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: DetectorLinkLostException) {
    throw e
} catch (e: Exception) {
    null
}
