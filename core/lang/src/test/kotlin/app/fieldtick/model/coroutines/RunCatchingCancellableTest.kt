package app.fieldtick.model.coroutines

import com.google.common.truth.Truth.assertThat
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertThrows
import org.junit.Test

class RunCatchingCancellableTest {
    @Test
    fun `returns the value on success`() {
        assertThat(runCatchingCancellable { 42 }.getOrNull()).isEqualTo(42)
    }

    @Test
    fun `captures ordinary exceptions and errors`() {
        val boom = IllegalStateException("boom")
        assertThat(runCatchingCancellable { throw boom }.exceptionOrNull()).isSameInstanceAs(boom)
        val err = AssertionError("err")
        assertThat(runCatchingCancellable { throw err }.exceptionOrNull()).isSameInstanceAs(err)
    }

    @Test
    fun `rethrows cancellation instead of capturing it`() {
        val c = CancellationException("cancelled")
        val thrown = assertThrows(CancellationException::class.java) { runCatchingCancellable<Unit> { throw c } }
        assertThat(thrown).isSameInstanceAs(c)
    }

    @Test
    fun `rethrows cancellation subclasses`() {
        class Cancelled : CancellationException("x")
        assertThrows(Cancelled::class.java) { runCatchingCancellable<Unit> { throw Cancelled() } }
    }

    @Test
    fun `supports non-local return from the block`() {
        fun f(): Int {
            runCatchingCancellable { return 7 }
            return 0
        }
        assertThat(f()).isEqualTo(7)
    }

    @Test
    fun `rethrowIfCancellation only throws for cancellation`() {
        IllegalArgumentException("x").rethrowIfCancellation()
        assertThrows(CancellationException::class.java) { CancellationException("x").rethrowIfCancellation() }
    }
}
