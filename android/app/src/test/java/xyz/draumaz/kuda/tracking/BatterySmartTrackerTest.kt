package xyz.draumaz.kuda.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.draumaz.kuda.data.TrackingState

class BatterySmartTrackerTest {

    @Test
    fun redLightGuardPreventsEarlySleep() {
        val decision = TrackerStateMachine.evaluate(
            TrackerStateMachine.TransitionInput(
                currentState = TrackingState.MOVING_VEHICLE,
                activityType = "STILL",
                stillSinceMs = 1_000_000L,
                nowMs = 1_060_000L, // only 1 minute
                recentSpeedMps = 0f,
                stationaryClusterCount = 1,
                stationaryClusterSpanMs = 0L,
            )
        )
        assertFalse(decision.enterSleep)
        assertEquals(TrackingState.MOVING_VEHICLE, decision.nextState)
    }

    @Test
    fun entersSleepAfterConfirmedStill() {
        val decision = TrackerStateMachine.evaluate(
            TrackerStateMachine.TransitionInput(
                currentState = TrackingState.MOVING_BALANCED,
                activityType = "STILL",
                stillSinceMs = 1_000_000L,
                nowMs = 1_150_000L, // 2.5 min
                recentSpeedMps = 0f,
                stationaryClusterCount = 2,
                stationaryClusterSpanMs = 120_000L,
            )
        )
        assertTrue(decision.enterSleep)
        assertEquals(TrackingState.STATIONARY_SLEEP, decision.nextState)
    }

    @Test
    fun aSingleDelayedFixDoesNotPutTheTrackerToSleep() {
        val input = TrackerStateMachine.TransitionInput(
            currentState = TrackingState.MOVING_BALANCED,
            activityType = "STILL",
            stillSinceMs = 1_000_000L,
            nowMs = 1_300_000L,
            recentSpeedMps = 0f,
            stationaryClusterCount = 1,
            stationaryClusterSpanMs = 0L,
        )
        assertFalse(TrackerStateMachine.evaluate(input).enterSleep)
        assertFalse(TrackerStateMachine.evaluate(input.copy(
            stationaryClusterCount = 2,
            stationaryClusterSpanMs = 90_000L,
        )).enterSleep)
    }

    @Test
    fun wakesFromSleepIntoVehicleOnHighSpeedOrActivity() {
        val decision = TrackerStateMachine.evaluate(
            TrackerStateMachine.TransitionInput(
                currentState = TrackingState.STATIONARY_SLEEP,
                activityType = "IN_VEHICLE",
                stillSinceMs = 0L,
                nowMs = 2_000_000L,
                recentSpeedMps = null,
                stationaryClusterCount = 0,
                stationaryClusterSpanMs = 0L,
            )
        )
        assertTrue(decision.exitSleep)
        assertEquals(TrackingState.MOVING_VEHICLE, decision.nextState)
    }

    @Test
    fun sustainedStationaryFixesOverrideStaleWalkingButNotFreshMovement() {
        val stopped = TrackerStateMachine.TransitionInput(
            currentState = TrackingState.MOVING_BALANCED,
            activityType = "WALKING",
            stillSinceMs = 0L,
            nowMs = 1_240_000L,
            recentSpeedMps = 0f,
            stationaryClusterCount = 3,
            stationaryClusterSpanMs = 240_000L,
        )
        assertTrue(TrackerStateMachine.evaluate(stopped).enterSleep)
        assertFalse(TrackerStateMachine.evaluate(stopped.copy(stationaryClusterSpanMs = 90_000L)).enterSleep)
        assertFalse(TrackerStateMachine.evaluate(stopped.copy(recentSpeedMps = 1.5f)).enterSleep)
        assertFalse(TrackerStateMachine.evaluate(stopped.copy(stationaryClusterCount = 1)).enterSleep)
    }
}
