package ua.ppsmonitor

/**
 * Bluetti Modbus-over-BLE, read only. Mirrors src/protocol.h on the ESP32: keep both in step.
 * Register maps follow warhammerkid/bluetti_mqtt and Patrick762/bluetti-bt-lib (MIT).
 */
object Bluetti {
    const val NONE = 65535
    /** A 16-bit Bluetooth SIG UUID expanded on the standard base UUID. */
    fun uuid16(short: Int) = java.util.UUID((short.toLong() shl 32) or 0x1000L, java.lang.Long.parseUnsignedLong("800000805f9b34fb", 16))
    val WRITE_UUID = uuid16(0xff02)
    val NOTIFY_UUID = uuid16(0xff01)
    val CCCD_UUID = uuid16(0x2902)
    val GAP_SERVICE = uuid16(0x1800)
    val DEVICE_NAME = uuid16(0x2a00)

    enum class Family(val label: String) { V1("v1"), V2("v2"), GRID("grid") }

    /** [voltage] is the register used to detect grid power, 0 if the model has none. */
    data class Model(val prefix: String, val family: Family, val voltage: Int, val wh: Int)

    // Longer prefixes first so that EP500P never matches EP500.
    val models = listOf(
        Model("AC200PL", Family.V1, 0, 2304), Model("AC200L", Family.V1, 0, 2048), Model("AC200M", Family.V1, 71, 2048),
        Model("AC300", Family.V1, 77, 0), Model("AC500", Family.V1, 77, 0),
        Model("EP500P", Family.V1, 77, 5100), Model("EP500", Family.V1, 77, 5100), Model("EB3A", Family.V1, 77, 268),
        Model("AC180T", Family.V2, 1314, 1152), Model("AC180P", Family.V2, 1314, 1440), Model("AC180", Family.V2, 1314, 1152),
        Model("AC70P", Family.V2, 1314, 864), Model("AC70", Family.V2, 1314, 768),
        Model("AC60P", Family.V2, 1314, 504), Model("AC60", Family.V2, 1314, 403),
        Model("AC50B", Family.V2, 0, 448), Model("AC2A", Family.V2, 0, 204), Model("AC2P", Family.V2, 0, 230),
        Model("AP300", Family.V2, 0, 0), Model("EL100V2", Family.V2, 1314, 1024), Model("EL30V2", Family.V2, 1314, 288),
        Model("EL10", Family.V2, 0, 0), Model("PR100V2", Family.V2, 0, 0), Model("PR30V2", Family.V2, 0, 0),
        Model("Handsfree", Family.V2, 0, 0),
        Model("EP2000", Family.GRID, 1314, 0), Model("EP800", Family.GRID, 1314, 0),
        Model("EP760", Family.GRID, 1314, 0), Model("EP600", Family.GRID, 1314, 0),
    )

    /** A Bluetti BLE name is the model followed by serial digits, e.g. AC1802330001234567. */
    fun findModel(name: String?): Model? {
        if (name == null) return null
        for (m in models) {
            if (!name.startsWith(m.prefix)) continue
            val rest = name.substring(m.prefix.length).removePrefix(" ")
            return if (rest.isNotEmpty() && rest.all { it in '0'..'9' }) m else null
        }
        return null
    }

    data class Range(val start: Int, val count: Int)

    /** The first range is required; later ones are best effort. */
    fun plan(m: Model): List<Range> = when (m.family) {
        Family.V1 -> listOfNotNull(Range(10, 40), if (m.voltage != 0) Range(70, 21) else null)
        Family.V2 -> listOfNotNull(Range(100, 47), if (m.voltage != 0) Range(m.voltage, 1) else null, Range(2011, 2))
        Family.GRID -> listOf(Range(100, 4), Range(1212, 1), Range(1313, 2), Range(1510, 1))
    }

    fun crc(data: ByteArray, length: Int = data.size): Int {
        var c = 0xffff
        for (i in 0 until length) {
            c = c xor (data[i].toInt() and 0xff)
            repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xa001 else c ushr 1 }
        }
        return c
    }

    fun readCommand(r: Range): ByteArray {
        val b = byteArrayOf(1, 3, (r.start shr 8).toByte(), r.start.toByte(), (r.count shr 8).toByte(), r.count.toByte(), 0, 0)
        val c = crc(b, 6)
        b[6] = c.toByte(); b[7] = (c shr 8).toByte()
        return b
    }

    enum class Result { MORE, DONE, REFUSED, BAD }

    /** Reassembles one reply that may arrive in several notifications. */
    class Collector {
        private val buf = ByteArray(2 * 62 + 5)
        private var used = 0
        private var want = 0
        var encrypted = false
            private set

        fun expect(count: Int) { used = 0; want = 2 * count + 5 }

        private fun u(i: Int) = buf[i].toInt() and 0xff

        fun feed(p: ByteArray): Result {
            // Encrypted firmware opens with a key exchange that starts with "**".
            if (used == 0 && p.size >= 2 && p[0] == '*'.code.toByte() && p[1] == '*'.code.toByte()) {
                encrypted = true
                return Result.BAD
            }
            for (byte in p) {
                if (used == 0 && byte.toInt() != 1) continue
                if (used >= buf.size) return Result.BAD
                buf[used++] = byte
                if (used == 2 && u(1) != 3 && u(1) != 0x83) { used = 0; continue }
                if (used == 5 && u(1) == 0x83) {
                    val c = crc(buf, 3)
                    used = 0
                    return if (u(3) == c and 0xff && u(4) == c shr 8) Result.REFUSED else Result.BAD
                }
                if (used == 3 && u(1) == 3 && u(2) + 5 != want) { used = 0; return Result.BAD }
                if (want != 0 && used == want) {
                    val c = crc(buf, want - 2)
                    return if (u(want - 2) == c and 0xff && u(want - 1) == c shr 8) Result.DONE else Result.BAD
                }
            }
            return Result.MORE
        }

        fun reg(i: Int) = (u(3 + 2 * i) shl 8) or u(4 + 2 * i)
    }

    class Reading {
        var soc10 = NONE; var input = NONE; var output = NONE
        var acIn = NONE; var dcIn = NONE; var acOut = NONE; var dcOut = NONE
        var ac10 = NONE; var full = 0; var left = 0
        var acOn = -1; var charging = -1
        var ms = 0L
    }

    /** Some firmware reports volts, some tenths of a volt. Normalise to tenths. */
    fun tenths(v: Int) = when {
        v == NONE -> NONE
        v in 80..300 -> v * 10
        v <= 3000 -> v
        else -> NONE
    }

    private fun add(a: Int, b: Int) = if (a == NONE || b == NONE) NONE else minOf(a + b, NONE - 1)

    fun apply(m: Model, r: Range, c: Collector, out: Reading) {
        fun at(address: Int) = if (address >= r.start && address < r.start + r.count) c.reg(address - r.start) else NONE
        fun soc(v: Int) = if (v <= 100) v * 10 else NONE
        when {
            m.family == Family.V1 && r.start == 10 -> {
                out.soc10 = soc(at(43))
                out.dcIn = at(36); out.acIn = at(37); out.acOut = at(38); out.dcOut = at(39)
                val on = at(48); out.acOn = if (on <= 1) on else -1
            }
            m.family == Family.V2 && r.start == 100 -> {
                out.soc10 = soc(at(102))
                out.dcOut = at(140); out.acOut = at(142); out.dcIn = at(144); out.acIn = at(146)
            }
            m.family == Family.GRID -> when (r.start) {
                100 -> out.soc10 = soc(at(102))
                1212 -> out.dcIn = at(1212)
                1313 -> out.acIn = at(1313)
                1510 -> { out.acOut = at(1510); out.dcOut = 0 }
            }
        }
        if (m.voltage != 0 && at(m.voltage) != NONE) out.ac10 = tenths(at(m.voltage))
        if (m.family == Family.V2 && r.start == 2011) { val on = at(2011); out.acOn = if (on <= 1) on else -1 }
    }

    private fun minutes(v: Float) = if (v >= 65534) 65534 else if (v < 1) 1 else v.toInt()

    /** Totals and estimates. Bluetti reports no runtime, so use the rated capacity with ~10% losses. */
    fun finish(m: Model, r: Reading) {
        r.input = add(r.acIn, r.dcIn)
        r.output = add(r.acOut, r.dcOut)
        r.full = 0; r.left = 0; r.charging = -1
        if (r.input == NONE || r.output == NONE || r.soc10 == NONE) return
        val net = r.input - r.output
        r.charging = if (net > 10) 1 else 0
        if (m.wh == 0) return
        val stored = m.wh * r.soc10 / 1000f
        val missing = m.wh - stored
        // On grid power the battery does not drain: show how long it would last at the current load.
        val drain = if (net < -10) -net else r.output
        if (net > 10 && r.soc10 < 1000) r.full = minutes(missing / (net * .9f) * 60)
        else if (net <= 10 && drain > 10) r.left = minutes(stored * .9f / drain * 60)
    }

    /** Mirrors alerts/grid.h: 1 grid present, 0 outage, -1 unknown. */
    fun gridState(ac10: Int, acWatts: Int): Int = when {
        ac10 in 1000..3000 -> 1
        ac10 == NONE -> if (acWatts in 1 until NONE) 1 else -1
        ac10 <= 32 && acWatts == 0 -> 0
        else -> -1
    }

    /** Two agreeing readings 2 s apart make a change. Returns 2 for an outage, 3 for restored power. */
    class GridFilter {
        var stable = -1; private set
        private var candidate = -1
        private var started = 0L
        private var last = 0L
        fun clear() { stable = -1; candidate = -1; started = 0; last = 0 }
        fun update(value: Int, now: Long): Int {
            if (last != 0L && now - last > 25000) clear()
            if (value < 0) { candidate = -1; return 0 }
            last = now
            if (candidate != value) { candidate = value; started = now; return 0 }
            if (now - started < 2000 || stable == value) return 0
            val previous = stable
            stable = value
            return if (previous < 0) 0 else if (stable == 1) 3 else 2
        }
    }
}
