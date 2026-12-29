package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Regression for a real bug report: closing an invite screen after group mode had shut down threw a
 * NullPointerException from `LinkManager.getScope` (the engine's scope is null once it is detached), taking the
 * app down. Late calls must now be harmless no-ops.
 */
class InviteAfterEngineStopTest {
    @Test fun closingAnInviteAfterTheEngineStoppedDoesNotCrash() {
        val net = SimNetwork(311)
        val a = net.node("A")
        Scenario.profile(a, "Alex")
        val g = a.exec { a.repo.createGroup("G") }
        val inv = a.exec { a.repo.beginInvite(g.id) }
        net.advance(1_000)

        // Group mode shuts down (app leaves the foreground service / the user switches it off): the scope goes away.
        a.exec { a.engine.detach() }
        assertThat(a.engine.scope).isNull()

        // The invite screen closes afterwards: this used to throw from `e.scope!!`.
        inv.close()
        net.advance(1_000)
        assertThat(net.errors).isEmpty()
    }

    @Test fun closingAJoinAfterTheEngineStoppedDoesNotCrash() {
        val net = SimNetwork(312)
        val a = net.node("A"); val b = net.node("B")
        net.link(a, b)
        Scenario.profile(a, "Alex"); Scenario.profile(b, "Jana")
        val g = a.exec { a.repo.createGroup("G") }
        val inv = a.exec { a.repo.beginInvite(g.id) }
        net.advance(1_000)
        val js = b.exec { b.repo.joinFromQr(inv.payload) }
        net.advance(1_000)

        b.exec { b.engine.detach() }
        js.close()
        net.advance(1_000)
        assertThat(net.errors).isEmpty()
    }
}
