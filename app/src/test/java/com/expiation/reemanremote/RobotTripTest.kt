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
            assertEquals("Was going to Bed 2 · Resume or cancel it on the robot", it.detail)
        }

        agent.tripStopped = null
        advanceTimeBy(500)
        assertEquals("cancelled on the robot: ready again", Tone.READY, rightNow(c.state.value).tone)
    }
}
