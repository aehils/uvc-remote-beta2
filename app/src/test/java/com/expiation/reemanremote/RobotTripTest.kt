package com.expiation.reemanremote

import com.expiation.reemanremote.ui.Tone
import com.expiation.reemanremote.ui.rightNow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * The robot's own trip (`trip` in /v1/state) on Right Now: a trip this phone didn't send, from the
 * robot's screen, its Resume, or another phone, says where it's going instead of just "Moving".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RobotTripTest {

    @Test fun theTripIsReadFromTheState() {
        val s = RobotAgent.parseState("""{"api":1,"lamp":{"state":"off"},"faults":[],"trip":{"goal":"Bed 2","toCharger":false,"stoppedByEstop":null}}""")!!
        assertEquals(AgentTrip("Bed 2", false, null), s.trip)
        val stopped = RobotAgent.parseState("""{"api":1,"lamp":{"state":"off"},"faults":[],"trip":{"goal":null,"toCharger":false,"stoppedByEstop":"Bed 1"}}""")!!
        assertEquals(AgentTrip(null, false, "Bed 1"), stopped.trip)
        assertNull("an older agent has none", RobotAgent.parseState("""{"api":1,"lamp":{"state":"off"},"faults":[]}""")!!.trip)
    }

    private fun TestScope.ready(): DriveController {
        val fake = FakeRobot({ testScheduler.currentTime * 1_000_000 }, Random(1), realistic = true, withAgent = true)
        val c = DriveController(backgroundScope, RobotApi("192.0.2.1"), fake, demo = true, now = { testScheduler.currentTime }, phoneId = "phone-test")
        c.resume()
        advanceTimeBy(2000)
        assertTrue(c.state.value.canDisinfect)
        return c
    }

    @Test fun rightNowSaysWhereTheRobotsOwnTripIsGoing() = runTest {
        val c = ready()
        val agent = c.demoRobot.agent!!
        assertEquals(Tone.READY, rightNow(c.state.value).tone)

        agent.tripGoal = "Bed 2"
        advanceTimeBy(500)
        rightNow(c.state.value).let {
            assertEquals("On the way to Bed 2", it.headline)
            assertEquals("Not from this phone", it.detail)
            assertEquals(Tone.BUSY, it.tone)
        }

        agent.tripGoal = "charging_approach"; agent.tripToCharger = true
        advanceTimeBy(500)
        assertEquals("Going to the charger", rightNow(c.state.value).headline)

        agent.tripGoal = null; agent.tripToCharger = false; agent.tripStopped = "Bed 2"
        advanceTimeBy(500)
        rightNow(c.state.value).let {
            assertEquals("Trip stopped by the e-stop", it.headline)
            assertEquals("Was going to Bed 2", it.detail)
        }

        agent.tripStopped = null
        advanceTimeBy(500)
        assertEquals("cancelled on the robot: ready again", Tone.READY, rightNow(c.state.value).tone)
    }

    private val wait = DriveController.TRIP_AUTO_RESUME_MS

    /** The e-stop stopped a trip to Bed 2, and is up again. */
    private fun TestScope.pausedTrip(): Pair<DriveController, FakeAgent> {
        val c = ready()
        val agent = c.demoRobot.agent!!
        agent.tripStopped = "Bed 2"
        advanceTimeBy(500)
        return c to agent
    }

    @Test fun thePopUpAsksAndTheTripGoesOnByItselfWhenNobodyAnswers() = runTest {
        val (c, agent) = pausedTrip()
        assertEquals("Bed 2", c.state.value.tripPause?.goal)
        advanceTimeBy(wait - 1_000)
        assertTrue("not before the bar runs out", agent.tripCalls.isEmpty())
        advanceTimeBy(1_500)
        assertEquals(listOf("resume"), agent.tripCalls)
        advanceTimeBy(500)
        assertNull(c.state.value.tripPause)
        assertEquals("On the way to Bed 2", rightNow(c.state.value).headline)
        assertNull("no alert", c.state.value.robotAlert)
    }

    @Test fun resumeNowGoesAtOnce() = runTest {
        val (c, agent) = pausedTrip()
        c.resumePausedTrip()
        advanceTimeBy(500)
        assertEquals(listOf("resume"), agent.tripCalls)
        advanceTimeBy(wait * 2)
        assertEquals("only once", listOf("resume"), agent.tripCalls)
    }

    @Test fun cancelTripEndsItAndNothingGoesOnLater() = runTest {
        val (c, agent) = pausedTrip()
        c.cancelPausedTrip()
        advanceTimeBy(wait * 2)
        assertEquals(listOf("cancel"), agent.tripCalls)
        assertNull(c.state.value.tripPause)
        assertEquals(Tone.READY, rightNow(c.state.value).tone)
    }

    @Test fun stopAnswersThePopUpAndTheTripNeverGoesOnByItself() = runTest {
        val (c, agent) = pausedTrip()
        c.stop()
        advanceTimeBy(wait * 2)
        assertTrue(agent.tripCalls.isEmpty())
        assertNull(c.state.value.tripPause)
        rightNow(c.state.value).let {
            assertEquals("the robot keeps it as stopped by the phone", "Trip stopped", it.headline)
            assertEquals("Was going to Bed 2 · Resume or cancel it on the robot", it.detail)
        }
    }

    @Test fun aTripAPhonesStopStoppedNeverGetsThePopUp() = runTest {
        val c = ready()
        val agent = c.demoRobot.agent!!
        agent.tripStopped = "Bed 2"; agent.tripStoppedByPhone = true
        advanceTimeBy(wait * 2)
        assertNull(c.state.value.tripPause)
        assertTrue(agent.tripCalls.isEmpty())
    }

    @Test fun noPopUpWhileTheEstopIsDownAndTheWaitStartsAgainFromFullWhenItsUp() = runTest {
        val (c, agent) = pausedTrip()
        advanceTimeBy(wait - 3_000)
        c.demoToggleEstop()
        advanceTimeBy(1_000)
        assertNull("down again: no pop-up, no countdown", c.state.value.tripPause)
        advanceTimeBy(wait * 2)
        assertTrue(agent.tripCalls.isEmpty())
        c.demoToggleEstop()
        advanceTimeBy(1_000)
        assertEquals("Bed 2", c.state.value.tripPause?.goal)
        advanceTimeBy(wait - 3_000)
        assertTrue("the full wait again", agent.tripCalls.isEmpty())
        advanceTimeBy(3_000)
        assertEquals(listOf("resume"), agent.tripCalls)
    }

    @Test fun anotherPhoneAnsweringFirstIsNoAlert() = runTest {
        val (c, agent) = pausedTrip()
        agent.tripStopped = null // resumed on another phone, before this one has read it
        c.resumePausedTrip()
        advanceTimeBy(500)
        assertNull(c.state.value.robotAlert)
    }
}
