package com.expiation.reemanremote

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading the Robot Controller's replies, and finding the right one on a network. */
class RobotAgentTest {

    /** What the agent's `AgentState.toJson()` writes, mid-run. */
    private val running = """{"api":1,"t":1793449020000,"lamp":{"state":"on","leftMs":84000,"countdownMs":null,"confirmed":false,""" +
        """"lastOffReason":null,"unlocked":true},"sensor":{"mode":"on","person":false,"mask":0,"lastSeenAgoMs":null,"healthy":true},""" +
        """"robot":{"estop":false,"moving":false,"battery":62,"charging":false},"ros":{"serial":true,"hostname":"wbot11u-250101-003-007"},""" +
        """"controller":"phone-1","faults":[]}"""

    /** Every fault the agent's `Fault` enum can report (December 2026) has words here, not a lower-cased name. */
    @Test fun everyAgentFaultHasWords() {
        val agentFaults = listOf("SERIAL_DOWN", "BOARD_SILENT", "NO_CORE_DATA", "NO_POSE", "ESTOP", "BUMPER", "CLIFF", "MOVING",
            "LOST_POSITION", "SENSOR_FAULT", "SENSOR_NO_ANSWER", "SENSOR_OFF", "PERSON", "CHARGE_TRIP", "MAP_CHANGING", "SCREEN_DRIVE")
        for (f in agentFaults) assertTrue("$f has no words", RobotAgent.faultText(f) != f.lowercase().replace('_', ' '))
        assertEquals("The robot is going to charge", RobotAgent.faultText("CHARGE_TRIP"))
    }

    @Test fun readsRobotRoutineDeletions() {
        val state = RobotAgent.parseState("""{"api":1,"lamp":{"state":"off"},"faults":[],"routines":{"deletedIds":["removed-id"]}}""")!!
        assertEquals(setOf("removed-id"), state.deletedRoutineIds)
    }

    @Test
    fun readsTheLiveState() {
        val s = RobotAgent.parseState(running)!!
        assertEquals(AgentLamp.ON, s.lamp)
        assertEquals(84_000L, s.leftMs)
        assertNull(s.countdownMs)
        assertEquals("phone-1", s.controller)
        assertEquals(62, s.battery)
        assertEquals(false, s.estop)
        assertTrue(s.unlocked)
    }

    @Test
    fun readsAPersonPauseAndFaults() {
        val s = RobotAgent.parseState(
            running.replace("\"state\":\"on\"", "\"state\":\"paused_person\"").replace("\"mask\":0", "\"mask\":12")
                .replace("\"faults\":[]", "\"faults\":[\"PERSON\",\"LOCKED\"]")
        )!!
        assertEquals(AgentLamp.PERSON, s.lamp)
        assertEquals("Front, Left", RobotAgent.domes(s.mask))
        // A person pauses a run; it doesn't refuse one. The lock does.
        assertEquals(listOf("Lamps are locked on this robot"), RobotAgent.blocking(s.faults))
    }

    @Test
    fun anUnknownLampWordIsOff() {
        assertEquals(AgentLamp.OFF, RobotAgent.parseState(running.replace("\"state\":\"on\"", "\"state\":\"dimmed\""))!!.lamp)
        assertNull(RobotAgent.parseState("not json"))
    }

    @Test
    fun readsInfoAndRefusals() {
        val i = RobotAgent.parseInfo("""{"api":1,"agent":"0.1","host":null,"lampsUnlocked":false}""")!!
        assertEquals(1, i.api)
        assertNull(i.host)
        assertFalse(i.fake)
        assertEquals(
            listOf("Emergency stop pressed", "The robot is moving"),
            RobotAgent.parseReasons("""{"ok":false,"requestId":"r","reasons":["Emergency stop pressed","The robot is moving"]}"""),
        )
    }

    @Test
    fun domesNameEachBit() {
        assertEquals("Back", RobotAgent.domes(0x01))
        assertEquals("Right", RobotAgent.domes(0x02))
        assertEquals("", RobotAgent.domes(0))
        assertEquals("Front, Right, Back, Left", RobotAgent.domes(0x0F))
    }

    // ------------------------------------------------------------------ finding it

    private val robot = "wbot11u-250101-003-007"
    private fun info(host: String?, version: String = "0.1") = AgentInfo(1, version, host, true)

    @Test
    fun onlyThisRobotsAgentIsTaken() {
        assertTrue(AgentFinder.accepts(info(robot), robot, demo = false))
        assertFalse("another robot's", AgentFinder.accepts(info("wbot11u-250101-003-008"), robot, demo = false))
        assertFalse("hostname not read yet", AgentFinder.accepts(info(null), robot, demo = false))
        assertFalse("a fake, for a real robot", AgentFinder.accepts(info(robot, RobotAgent.FAKE_VERSION), robot, demo = false))
        // DEMO takes only a fake, so it can never reach a real robot's lamps.
        assertTrue(AgentFinder.accepts(info(null, RobotAgent.FAKE_VERSION), null, demo = true))
        assertFalse(AgentFinder.accepts(info(robot), robot, demo = true))
    }

    @Test
    fun triesTheLastAddressThenNsdThenTheNetwork() = runBlocking {
        val asked = mutableListOf<String>()
        val agents = mapOf("10.0.0.9:8765" to info(robot), "10.0.0.5:8765" to info("other"))
        val found = AgentFinder.find(
            robot, demo = false, last = "10.0.0.7:8765",
            nsd = { listOf(NsdHit("10.0.0.5:8765", "other"), NsdHit("10.0.0.6:8765", null)) },
            scan = { listOf("10.0.0.7:8765", "10.0.0.8:8765", "10.0.0.9:8765") },
            info = { a -> synchronized(asked) { asked += a }; agents[a] },
        )
        assertEquals("10.0.0.9:8765", found?.address)
        assertEquals("last address first", "10.0.0.7:8765", asked.first())
        assertFalse("an NSD hit naming another robot isn't asked", "10.0.0.5:8765" in asked)
        assertTrue("one with no host is", "10.0.0.6:8765" in asked)
        assertEquals("the last address isn't asked twice", 1, asked.count { it == "10.0.0.7:8765" })
    }

    @Test
    fun noHostnameNoSearch() = runBlocking {
        assertNull(AgentFinder.find(null, demo = false, last = null, nsd = { error("not asked") }, scan = { error("not asked") }, info = { error("not asked") }))
    }

    @Test
    fun voiceVolumeIsReadWhenTheAgentHasIt() {
        val old = """{"api":1,"lamp":{"state":"off"},"faults":[]}"""
        assertNull(RobotAgent.parseState(old)!!.voiceVolume)
        val s = RobotAgent.parseState("""{"api":1,"lamp":{"state":"off"},"faults":[],"voice":{"volume":45,"floor":30}}""")!!
        assertEquals(45, s.voiceVolume)
        assertEquals(30, s.voiceFloor)
        assertEquals(30, RobotAgent.parseVoiceVolume("""{"ok":true,"reasons":[],"voiceVolume":30}"""))
        assertNull(RobotAgent.parseVoiceVolume("""{"ok":false}"""))
    }

    @Test
    fun headUnitWifiOnlyFromAnAgentThatReportsIt() {
        val base = """{"api":1,"lamp":{"state":"off"},"faults":[]"""
        assertNull("no wifi at all", RobotAgent.parseState("$base}")!!.wifi)
        assertNull("brief C's setup fields only", RobotAgent.parseState("""$base,"wifi":{"state":"idle","headOk":null}}""")!!.wifi)
        val w = RobotAgent.parseState("""$base,"wifi":{"state":"idle","rssi":-77,"mhz":5180,"weak":true}}""")!!.wifi!!
        assertEquals(HeadWifi(-77, 5180, true), w)
        assertEquals("-77 dBm · 5 GHz · weak", RobotAgent.wifiText(w))
        val unknown = RobotAgent.parseState("""$base,"wifi":{"rssi":null,"mhz":null,"weak":false}}""")!!.wifi!!
        assertEquals("Unknown", RobotAgent.wifiText(unknown))
        assertEquals("2.4 GHz", RobotAgent.wifiText(HeadWifi(null, 2437, false)))
    }

    @Test
    fun chargeStateInWords() {
        val base = """{"api":1,"lamp":{"state":"off"},"faults":[]"""
        assertNull(RobotAgent.parseState("$base}")!!.charge)
        val c = RobotAgent.parseState("""$base,"charge":{"state":"failed","reason":"No charging pile on the map","lowBattery":30}}""")!!.charge!!
        assertEquals(AgentCharge("failed", "No charging pile on the map", 30), c)
        assertEquals("No charging pile on the map", RobotAgent.chargeText(c))
        assertNull(RobotAgent.chargeText(c.copy(state = "ok")))
        assertEquals("Going to charge", RobotAgent.chargeText(c.copy(state = "going")))
        assertTrue(c.copy(state = "warning").leaving)
        assertEquals(40, RobotAgent.parseLowBattery("""{"ok":true,"lowBattery":40,"voiceVolume":60}"""))
        val sent = org.json.JSONObject(RobotAgent.lowBatteryJson(40, "p"))
        assertEquals(40, sent.getInt("lowBattery"))
        assertEquals("p", sent.getString("controller"))
    }
}
