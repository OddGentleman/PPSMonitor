package ua.ppsmonitor

/** Decisions for the background alerts, free of Android types so they can be unit tested. */
object Alerts {
    /** No battery level announced yet. */
    const val NONE = 101
    /** Charge must rise this many percent above an announced level before it can be announced again. */
    const val REARM = 5

    /**
     * Battery levels: [levels] such as 30, 15, 5 and the lowest one already announced.
     * Returns the level to announce now (or null) and the new announced level.
     * Each level is announced once on the way down and again only after the charge rose by [REARM].
     */
    fun battery(levels: List<Int>, soc: Double, announced: Int): Pair<Int?, Int> {
        val reached = levels.filter { soc <= it }.minOrNull()
        if (reached != null && reached < announced) return reached to reached
        if (announced != NONE && soc >= announced + REARM) return null to (reached ?: NONE)
        return null to announced
    }

    /** No fresh reading for this long means the link is lost: three minutes, or two missed refreshes. */
    fun linkGraceMs(updateMinutes: Int) = if (updateMinutes <= 0) 3 * 60000L else (updateMinutes + 2) * 60000L
}
