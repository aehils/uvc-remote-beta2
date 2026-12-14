package com.expiation.reemanremote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * This phone's routines go to the Robot Controller (`POST /v1/routines/replace`) when it connects
 * and after each change, so the robot's own screen can start them. A robot with two lists
 * (2026-11-10) holds them under "On <this phone>", apart from its own saved ones, and lets them go
 * once the phone has been away: then they go again. An older robot keeps one phone's list: sent only
 * when owed, never just because the lists differ. Against the DEMO robot's in-app fake agent, in
 * virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RoutineSyncTest {

    private fun TestScope.ready(perPhone: Boolean = true): Pair<DriveController, FakeAgent> {
        val fake = FakeRobot({ testScheduler.currentTime * 1_000_000 }, Random(1), realistic = true, withAgent = true)
        fake.agent!!.routinesPerPhone = perPhone
        val c = DriveController(backgroundScope, RobotApi("192.0.2.1"), fake, demo = true, now = { testScheduler.currentTime },
            phoneId = "phone-test", phoneName = "Ward phone")
        c.resume()
        advanceTimeBy(2000)
        return c to fake.agent!!
    }

    private fun TestScope.waitFor(c: DriveController, maxMs: Long = 60_000, cond: () -> Boolean) {
        val start = currentTime
        while (!cond()) {
            check(currentTime - start < maxMs) { "timed out\n" + c.state.value.log.joinToString("\n") }
            advanceTimeBy(50)
        }
    }

    private fun sends(c: DriveController) = c.state.value.log.count { "Routines on the robot" in it }
    private val ward = DisinfectionTask("", "Ward", listOf(TaskStop("Point 1", 1)), whenDone = WhenDone.STAY)

    @Test
    fun aConnectAndEachChangeSendTheWholeListWithItsFingerprint() = runTest {
        val (c, agent) = ready()
        waitFor(c) { agent.routinesRev == RobotAgent.routinesRev(c.state.value.tasks) }
        c.saveTask(ward)
        waitFor(c) { agent.routinesCount == 1 }
        assertEquals(RobotAgent.routinesRev(c.state.value.tasks), agent.routinesRev)
        c.deleteTask(c.state.value.tasks.single().id)
        waitFor(c) { agent.routinesCount == 0 }
    }

    @Test
    fun backOnARobotThatHasThisListAlreadySendsNothing() = runTest {
        val (c, agent) = ready()
        c.saveTask(ward)
        waitFor(c) { agent.routinesCount == 1 }
        val before = sends(c)
        agent.down = true
        waitFor(c) { c.state.value.agent?.reachable == false }
        agent.down = false
        waitFor(c) { c.state.value.agent?.reachable == true }
        advanceTimeBy(5_000)
        assertEquals("the robot already had this phone's list", before, sends(c))
    }

    @Test
    fun theListGoesWithThisPhonesName() = runTest {
        val (c, agent) = ready()
        c.saveTask(ward)
        waitFor(c) { agent.routinesCount == 1 }
        assertEquals("Ward phone", agent.routinesName)
        assertEquals("phone-test", org.json.JSONObject(RobotAgent.routinesReplaceJson(c.state.value.tasks, "r", "Ward phone", "phone-test")).getString("controller"))
        assertFalse("no name: none sent", org.json.JSONObject(RobotAgent.routinesReplaceJson(emptyList(), "r")).has("name"))
    }

    @Test
    fun aRobotThatLetThisPhonesListGoGetsItAgainWithoutAReconnect() = runTest {
        val (c, agent) = ready()
        c.saveTask(ward)
        waitFor(c) { agent.routinesCount == 1 }
        // The robot heard nothing from this phone for a while and dropped its list; the link never broke.
        agent.routinesCount = 0
        agent.routinesRev = null
        waitFor(c) { agent.routinesCount == 1 }
        assertEquals(RobotAgent.routinesRev(c.state.value.tasks), agent.routinesRev)
    }

    @Test
    fun saveToRobotKeepsTheRoutineOnTheRobotItselfAndSaysSo() = runTest {
        val (c, agent) = ready()
        c.saveTask(ward)
        waitFor(c) { agent.routinesCount == 1 }
        assertTrue(c.state.value.canSaveToRobot)
        val id = c.state.value.tasks.single().id
        c.saveTaskToRobot(id)
        waitFor(c) { c.state.value.robotSave?.sending == false }
        assertEquals(RobotSave(id, sending = false, ok = true, text = "Saved on the robot"), c.state.value.robotSave)
        assertEquals("Ward", agent.savedOnRobot[id]?.name)
        // Saving again updates it there, not a second copy; deleting it here leaves the robot's.
        c.saveTask(c.state.value.tasks.single().copy(name = "Ward, evening"))
        c.saveTaskToRobot(id)
        waitFor(c) { agent.savedOnRobot[id]?.name == "Ward, evening" }
        assertEquals(1, agent.savedOnRobot.size)
        c.deleteTask(id)
        waitFor(c) { agent.routinesCount == 0 }
        assertEquals(1, agent.savedOnRobot.size)
    }

    @Test
    fun anOlderRobotOffersNoSaveToRobot() = runTest {
        val (c, _) = ready(perPhone = false)
        waitFor(c) { c.state.value.agent?.reachable == true }
        assertFalse(c.state.value.canSaveToRobot)
    }

    @Test
    fun saveToRobotWithTheRobotUnreachableSaysSo() = runTest {
        val (c, agent) = ready()
        c.saveTask(ward)
        agent.down = true
        waitFor(c) { c.state.value.agent?.reachable == false }
        c.saveTaskToRobot(c.state.value.tasks.single().id)
        assertEquals("Not connected to the robot.", c.state.value.robotSave?.text)
        assertTrue(agent.savedOnRobot.isEmpty())
    }

    @Test
    fun aRobotWithTwoListsSaysSoInItsState() {
        val two = RobotAgent.parseState(STATE.replace("\"routines\":{", "\"routines\":{\"phones\":[],"))!!
        assertTrue(two.routinesPerPhone)
        assertFalse(RobotAgent.parseState(STATE)!!.routinesPerPhone)
    }

    @Test
    fun onAnOlderRobotAnotherPhonesListIsNotOverwrittenWhileThisOneStaysConnected() = runTest {
        val (c, agent) = ready(perPhone = false)
        c.saveTask(ward)
        waitFor(c) { agent.routinesCount == 1 }
        // Another phone connects and hands over its own set.
        agent.routinesCount = 3
        agent.routinesRev = "another-phone"
        advanceTimeBy(10_000)
        assertEquals(3, agent.routinesCount)
        assertEquals("another-phone", agent.routinesRev)
    }

    private companion object {
        const val STATE = """{"api":1,"lamp":{"state":"off"},"sensor":{"mode":"off"},"robot":{},"faults":[],""" +
            """"routines":{"unlocked":true,"phoneAwayCarriesOn":true,"count":0,"rev":null}}"""
    }

    @Test
    fun aMapChangeOnTheRobotHoldsBackDrivingAndMapChanges() = runTest {
        val (c, _) = ready()
        val idle = c.state.value
        assertTrue(idle.canDrive)
        assertTrue(idle.canChangeMap)
        val changing = idle.copy(mapChanging = true)
        assertFalse(changing.canDrive)
        assertFalse(changing.canTravel)
        assertFalse(changing.canChangeMap)
    }
}
