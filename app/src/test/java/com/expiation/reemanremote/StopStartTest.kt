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
 * From the failure of 2026-11-10: STOP / OFF waited behind a slow lamp ON. (Its other half, a
 * routine's lamps refused while the robot settled, is the robot's now: routines run there.) DEMO
 * robot, virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StopStartTest {

    private fun TestScope.ready(): DriveController {
        val fake = FakeRobot({ testScheduler.currentTime * 1_000_000 }, Random(1), realistic = true, withAgent = true)
        val c = DriveController(backgroundScope, RobotApi("192.0.2.1"), fake, demo = true, now = { testScheduler.currentTime }, phoneId = "phone-test")
        c.resume()
        advanceTimeBy(2000)
        c.loadPoints()
        waitFor(c) { it.points is Points.Loaded }
        return c
    }

    private fun TestScope.waitFor(c: DriveController, maxMs: Long = 120_000, cond: (RemoteState) -> Boolean) {
        val start = currentTime
        while (!cond(c.state.value)) {
            check(currentTime - start < maxMs) { "timed out\n" + log(c) }
            advanceTimeBy(50)
        }
    }

    private fun log(c: DriveController) = c.state.value.log.reversed().joinToString("\n")
    private fun agent(c: DriveController) = c.demoRobot.agent!!
    private fun TestScope.ns(ms: Long) = (currentTime + ms) * 1_000_000

    @Test
    fun offIsNotHeldUpBehindASlowLampOn() = runTest {
        val c = ready()
        waitFor(c) { it.canDisinfect }
        agent(c).lampOnDelayMs = 15_000
        c.setUvSettings(UvSettings(minutes = 1, delaySeconds = 15))
        c.startDisinfection()
        waitFor(c) { it.uv is Uv.Starting }
        advanceTimeBy(500)
        c.stopDisinfection()
        val asked = currentTime
        waitFor(c, maxMs = 20_000) { !it.lampsOffOwed }
        assertTrue("OFF settled in ${currentTime - asked} ms\n" + log(c), currentTime - asked < 3_000)
        advanceTimeBy(30_000)
        assertFalse("a late ON never lights after OFF\n" + log(c), c.demoRobot.isUvOn)
    }
}
