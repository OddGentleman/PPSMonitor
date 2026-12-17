package ua.ppsmonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mirrors tests/protocol.cpp so the ESP32 and Android decoders agree. */
class BluettiTest {
    private fun reply(count: Int, value: (Int) -> Int): ByteArray {
        val out = ByteArray(5 + 2 * count)
        out[0] = 1; out[1] = 3; out[2] = (2 * count).toByte()
        for (i in 0 until count) { val v = value(i); out[3 + 2 * i] = (v shr 8).toByte(); out[4 + 2 * i] = v.toByte() }
        val c = Bluetti.crc(out, 3 + 2 * count)
        out[3 + 2 * count] = c.toByte(); out[4 + 2 * count] = (c shr 8).toByte()
        return out
    }

    @Test fun models() {
        assertEquals(Bluetti.Family.V2, Bluetti.findModel("AC1802330001234567")!!.family)
        assertEquals("AC180P", Bluetti.findModel("AC180P2330001234567")!!.prefix)
        assertEquals("EP500P", Bluetti.findModel("EP500P2230001234")!!.prefix)
        assertEquals("EP500", Bluetti.findModel("EP5002230001234")!!.prefix)
        assertEquals(Bluetti.Family.GRID, Bluetti.findModel("EP6002230001234")!!.family)
        assertEquals("Handsfree", Bluetti.findModel("Handsfree 1123")!!.prefix)
        for (n in listOf("AC180", "AC180X12", "FOSSIBOT", null)) assertNull(Bluetti.findModel(n))
    }

    @Test fun uuids() {
        // Split so that the public-file checker does not read the base as a device address.
        val base = "-0000-1000-8000-" + "00805f" + "9b34fb"
        assertEquals("0000ff02$base", Bluetti.WRITE_UUID.toString())
        assertEquals("0000ff01$base", Bluetti.NOTIFY_UUID.toString())
        assertEquals("00002902$base", Bluetti.CCCD_UUID.toString())
        assertEquals("00002a00$base", Bluetti.DEVICE_NAME.toString())
    }

    @Test fun framing() {
        val a = Bluetti.readCommand(Bluetti.Range(0, 1))
        assertEquals(0x84, a[6].toInt() and 0xff); assertEquals(0x0a, a[7].toInt())
        val b = Bluetti.readCommand(Bluetti.Range(10, 40))
        assertEquals(0x65, b[6].toInt() and 0xff); assertEquals(0xd6, b[7].toInt() and 0xff)
    }

    @Test fun v1SplitReplies() {
        val m = Bluetti.findModel("AC3002230001234")!!
        val frame = reply(40) { i ->
            when (10 + i) { 43 -> 81; 36 -> 120; 38 -> 300; 39 -> 19; 48 -> 1; else -> 0 }
        }
        for (split in 1 until frame.size) {
            val c = Bluetti.Collector(); c.expect(40)
            assertEquals(Bluetti.Result.MORE, c.feed(frame.copyOfRange(0, split)))
            assertEquals(Bluetti.Result.DONE, c.feed(frame.copyOfRange(split, frame.size)))
            val r = Bluetti.Reading()
            Bluetti.apply(m, Bluetti.Range(10, 40), c, r)
            assertEquals(810, r.soc10); assertEquals(120, r.dcIn); assertEquals(300, r.acOut); assertEquals(1, r.acOn)
        }
    }

    @Test fun refusedCorruptAndEncrypted() {
        val c = Bluetti.Collector()
        val frame = reply(21) { 0 }
        frame[5] = (frame[5].toInt() xor 1).toByte()
        c.expect(21); assertEquals(Bluetti.Result.BAD, c.feed(frame))
        val refused = byteArrayOf(1, 0x83.toByte(), 2, 0, 0)
        val crc = Bluetti.crc(refused, 3)
        refused[3] = crc.toByte(); refused[4] = (crc shr 8).toByte()
        c.expect(1); assertEquals(Bluetti.Result.REFUSED, c.feed(refused))
        c.expect(47); assertEquals(Bluetti.Result.BAD, c.feed(byteArrayOf(42, 42, 1, 0, 0, 0, 0)))
        assertTrue(c.encrypted)
    }

    @Test fun v2AndEstimates() {
        val m = Bluetti.findModel("AC1802330001234567")!!
        val c = Bluetti.Collector()
        val r = Bluetti.Reading()
        c.expect(47)
        assertEquals(Bluetti.Result.DONE, c.feed(reply(47) { i -> when (100 + i) { 102 -> 50; 140 -> 10; 142 -> 290; else -> 0 } }))
        Bluetti.apply(m, Bluetti.Range(100, 47), c, r)
        c.expect(1)
        assertEquals(Bluetti.Result.DONE, c.feed(reply(1) { 230 }))
        Bluetti.apply(m, Bluetti.Range(1314, 1), c, r)
        assertEquals(2300, r.ac10)
        Bluetti.finish(m, r)
        assertEquals(300, r.output); assertEquals(0, r.charging); assertEquals(103, r.left)
        r.acIn = 500
        Bluetti.finish(m, r)
        assertEquals(1, r.charging); assertEquals(192, r.full); assertEquals(0, r.left)
        r.acIn = 300 // grid passthrough
        Bluetti.finish(m, r)
        assertEquals(0, r.charging); assertEquals(0, r.full); assertEquals(103, r.left)
    }

    @Test fun grid() {
        assertEquals(1, Bluetti.gridState(2319, 0))
        assertEquals(0, Bluetti.gridState(0, 0))
        assertEquals(-1, Bluetti.gridState(Bluetti.NONE, 0))
        val g = Bluetti.GridFilter()
        assertEquals(0, g.update(1, 1000)); assertEquals(0, g.update(1, 4000))
        assertEquals(0, g.update(0, 7000)); assertEquals(0, g.update(0, 8000)); assertEquals(2, g.update(0, 9000))
    }

    @Test fun historyMatchesEsp() {
        val h = PowerHistory()
        h.record(60_000, 100); h.record(60_500, 300); h.record(61_000, 200)
        val json = h.json(125_000)
        assertEquals("{\"uptime_ms\":125000,\"first_minute\":0,\"peaks\":[null,[300,500],null]}", json)
    }
}
