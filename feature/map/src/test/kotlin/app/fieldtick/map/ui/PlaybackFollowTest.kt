package app.fieldtick.map.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackFollowTest {
    private val insets = FollowInsets(left = 50, top = 100, right = 50, bottom = 400)
    private val w = 1000
    private val h = 2000

    // Free area: x 50..950, y 100..1600; centre (500, 850); dead zone is the middle 60% of it.
    private fun decide(x: Float?, y: Float?, follow: Boolean = true, recenter: Boolean = false, inFlight: Boolean = false) =
        PlaybackFollow.decide(follow, x, y, w, h, insets, recenter, inFlight)

    @Test fun markerInTheDeadZoneLeavesTheCameraAlone() {
        assertEquals(FollowAction.Hold, decide(500f, 850f))
        assertEquals(FollowAction.Hold, decide(700f, 1100f))
    }

    @Test fun markerNearTheEdgeOfTheFreeAreaPansAndNeverChangesZoom() {
        val a = decide(900f, 850f)
        assertTrue(a is FollowAction.Pan)
        // The action type has no zoom at all: zoom is the user's.
        assertTrue((a as FollowAction.Pan).durationMs in 400..900)
    }

    @Test fun markerBehindTheTransportBarPansBackIntoView() {
        assertTrue(decide(500f, 1800f) is FollowAction.Pan)
    }

    @Test fun markerOffScreenJumps() {
        assertEquals(FollowAction.Jump, decide(-300f, 850f))
        assertEquals(FollowAction.Jump, decide(500f, 5000f))
    }

    @Test fun afterAUserGestureNothingMovesUntilFollowIsBackOn() {
        assertEquals(FollowAction.Hold, decide(900f, 850f, follow = false))
        assertEquals(FollowAction.Hold, decide(-300f, 850f, follow = false))
        assertTrue(decide(900f, 850f, follow = true) is FollowAction.Pan)
    }

    @Test fun locateButtonRecentresEvenInsideTheDeadZone() {
        assertTrue(decide(520f, 860f, recenter = true) is FollowAction.Pan)
    }

    @Test fun aRunningPanIsNotRestartedWhileTheMarkerIsStillWellInView() {
        assertEquals(FollowAction.Hold, decide(900f, 850f, inFlight = true))
        // ...but a marker that outran it is caught at once.
        assertEquals(FollowAction.Jump, decide(-50f, 850f, inFlight = true))
    }

    @Test fun seekInsideTheViewKeepsTheCameraAndFarSeekJumps() {
        assertEquals(FollowAction.Hold, decide(600f, 700f))
        assertEquals(FollowAction.Jump, decide(4000f, -2000f))
    }

    @Test fun noProjectionYetOrEmptyViewHolds() {
        assertEquals(FollowAction.Hold, decide(null, null))
        assertEquals(FollowAction.Hold, PlaybackFollow.decide(true, 10f, 10f, 0, 0, insets))
    }

    @Test fun insetsThatLeaveNothingFallBackToTheWholeView() {
        val big = FollowInsets(600, 1000, 600, 1000)
        assertEquals(FollowAction.Hold, PlaybackFollow.decide(true, 500f, 1000f, w, h, big))
    }

    @Test fun panDurationFollowsTheTickInterval() {
        val slow = PlaybackFollow.decide(true, 900f, 850f, w, h, insets, tickIntervalMs = 100) as FollowAction.Pan
        val fast = PlaybackFollow.decide(true, 900f, 850f, w, h, insets, tickIntervalMs = 250) as FollowAction.Pan
        assertTrue(slow.durationMs <= fast.durationMs)
    }

    @Test fun targetIsTheCentreOfTheFreeArea() {
        assertEquals(500f to 850f, PlaybackFollow.targetScreen(w, h, insets))
    }
}
