package ua.ppsmonitor

/**
 * The highest output power of each minute for the last 24 hours, in RAM.
 * Same layout and JSON as src/history.h so the shared chart code can read either.
 * Minutes count from [android.os.SystemClock.elapsedRealtime], never from wall time.
 */
class PowerHistory {
    companion object {
        const val MINUTES = 24 * 60
        const val CAPACITY = MINUTES + 1
        const val MISSING = -1L
        fun minute(ms: Long) = ms / 60000
        fun start(end: Long) = if (end > MINUTES) end - MINUTES else 0
    }

    private val bins = LongArray(CAPACITY) { MISSING }
    private var last = 0L

    @Synchronized
    fun record(ms: Long, watts: Int) {
        if (ms < 0 || watts < 0 || watts >= Bluetti.NONE) return
        val m = minute(ms)
        if (m < last) return
        if (m - last >= CAPACITY) bins.fill(MISSING)
        else for (n in last until m) bins[((n + 1) % CAPACITY).toInt()] = MISSING
        last = m
        val i = (m % CAPACITY).toInt()
        val v = bins[i]
        if (v == MISSING || watts > (v shr 16)) bins[i] = (watts.toLong() shl 16) or (ms % 60000)
    }

    @Synchronized
    fun get(m: Long): Long = if (m > last || last - m >= CAPACITY) MISSING else bins[(m % CAPACITY).toInt()]

    fun json(now: Long): String {
        val end = minute(now)
        val first = start(end)
        val out = StringBuilder(16000)
        out.append("{\"uptime_ms\":").append(now).append(",\"first_minute\":").append(first).append(",\"peaks\":[")
        for (m in first..end) {
            if (m != first) out.append(',')
            val v = get(m)
            if (v == MISSING) out.append("null")
            else out.append('[').append(v shr 16).append(',').append(v and 0xffff).append(']')
        }
        return out.append("]}").toString()
    }
}
