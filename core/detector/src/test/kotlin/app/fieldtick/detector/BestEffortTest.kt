package app.fieldtick.detector

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Test

class BestEffortTest {
    @Test fun anOrdinaryFailureDegradesToNull() = runTest {
        assertThat(bestEffort<String> { throw DetectorTimeoutException("no reply") }).isNull()
        assertThat(bestEffort<String> { throw DetectorProtocolException("bad") }).isNull()
        assertThat(bestEffort<String> { throw IllegalStateException("parser") }).isNull()
        assertThat(bestEffort { "ok" }).isEqualTo("ok")
    }

    @Test fun aLostLinkFailsTheHandshake() = runTest {
        val e = runCatching { bestEffort<String> { throw DetectorLinkLostException("gone") } }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorLinkLostException::class.java)
    }

    @Test fun cancellationIsNeverSwallowed() = runTest {
        val e = runCatching { bestEffort<String> { throw CancellationException("cancelled") } }.exceptionOrNull()
        assertThat(e).isInstanceOf(CancellationException::class.java)
    }
}
