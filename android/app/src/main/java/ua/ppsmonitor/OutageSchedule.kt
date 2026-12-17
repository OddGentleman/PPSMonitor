package ua.ppsmonitor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Planned outages in Ivano-Frankivsk (Prykarpattiaoblenergo), from the service behind svitlo.oe.if.ua:
 * GET https://be-svitlo.oe.if.ua/schedule-by-queue?queue=4.2
 * The dashboard reads the same JSON from the app's /schedule; the alerts use the cached periods.
 */
object OutageSchedule {
    val ZONE: TimeZone = TimeZone.getTimeZone("Europe/Kyiv")
    private const val URL = "https://be-svitlo.oe.if.ua/schedule-by-queue?queue="

    /** One day: outage periods in minutes from midnight, end exclusive, sorted and merged. */
    class Day(val date: String, val off: List<IntRange>, val updated: String) {
        fun periods() = if (off.isEmpty()) "без відключень" else off.joinToString(", ") { hm(it.first) + "–" + hm(it.last + 1) }

        /** The utility's own form, so the page parses one format. */
        fun json(group: String): JSONObject = JSONObject().put("eventDate", date)
            .put("scheduleApprovedSince", if (updated.isEmpty()) "" else "$date $updated")
            .put("queues", JSONObject().put(group, JSONArray(off.map {
                JSONObject().put("from", hm(it.first)).put("to", hm((it.last + 1) % 1440))
            })))
    }

    enum class Change { NONE, PUBLISHED, CHANGED }

    fun validGroup(group: String) = Regex("[1-9][0-9]?\\.[1-9]").matches(group)

    fun hm(minutes: Int) = "%02d:%02d".format(Locale.ROOT, minutes / 60, minutes % 60)

    private fun day(offsetDays: Int, now: Long) = Calendar.getInstance(ZONE).apply {
        timeInMillis = now; add(Calendar.DAY_OF_MONTH, offsetDays)
    }

    fun dateOf(offsetDays: Int, now: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("dd.MM.yyyy", Locale.ROOT).apply { timeZone = ZONE }.format(day(offsetDays, now).time)

    /** Epoch ms of [minute] past midnight (Kyiv) on the day [offsetDays] after [now]'s. 1440 is the next midnight. */
    fun at(offsetDays: Int, minute: Int, now: Long = System.currentTimeMillis()): Long = day(offsetDays, now).apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.MINUTE, minute)
    }.timeInMillis

    // ---- Parsing, free of Android types so it can be unit tested ----

    private fun minutes(hm: String): Int? {
        val m = Regex("(\\d{1,2}):(\\d{2})").matchEntire(hm.trim()) ?: return null
        val min = m.groupValues[2].toInt()
        val v = m.groupValues[1].toInt() * 60 + min
        return if (min < 60 && v <= 1440) v else null
    }

    /**
     * [{eventDate:"DD.MM.YYYY", scheduleApprovedSince, queues:{"4.2":[{from:"HH:mm",to:"HH:mm"}]}}], or the same
     * list in {schedule:[...]}. An empty list is a day without outages; a day without the queue or with a bad time
     * is skipped. Mirrors parse() in tv/schedule.js.in.
     */
    fun parse(text: String, group: String): List<Day> {
        val trimmed = text.trim()
        val days = try {
            when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("schedule") ?: return emptyList()
                else -> return emptyList()
            }
        } catch (_: Exception) { return emptyList() }
        val out = mutableListOf<Day>()
        day@ for (i in 0 until days.length()) {
            val d = days.optJSONObject(i) ?: continue
            val date = d.optString("eventDate")
            if (!Regex("\\d{2}\\.\\d{2}\\.\\d{4}").matches(date)) continue
            val list = d.optJSONObject("queues")?.optJSONArray(group) ?: continue
            val raw = mutableListOf<Pair<Int, Int>>()
            for (k in 0 until list.length()) {
                val iv = list.optJSONObject(k) ?: continue@day
                val from = minutes(iv.optString("from")) ?: continue@day
                val to = minutes(iv.optString("to")) ?: continue@day
                if (from >= 1440) continue@day
                raw += from to (if (to <= from) 1440 else to) // 00:00, or past midnight: until the end of the day
            }
            val merged = mutableListOf<IntArray>()
            for ((a, b) in raw.sortedBy { it.first }) {
                val last = merged.lastOrNull()
                if (last != null && a <= last[1]) last[1] = maxOf(last[1], b) else merged += intArrayOf(a, b)
            }
            val updated = Regex("\\d{2}:\\d{2}").findAll(d.optString("scheduleApprovedSince")).lastOrNull()?.value ?: ""
            out += Day(date, merged.map { it[0] until it[1] }, updated)
        }
        return out
    }

    // ---- Fetching and cache ----

    private fun prefs(context: Context) = context.getSharedPreferences("schedule", Context.MODE_PRIVATE)

    private fun store(d: Day) = JSONObject().put("date", d.date).put("updated", d.updated)
        .put("off", JSONArray(d.off.map { JSONArray(listOf(it.first, it.last + 1)) }))

    private fun load(o: JSONObject): Day {
        val arr = o.getJSONArray("off")
        val off = (0 until arr.length()).map { i -> arr.getJSONArray(i).let { it.getInt(0) until it.getInt(1) } }
        return Day(o.getString("date"), off, o.optString("updated"))
    }

    /** Cached days for the configured queue, keyed by date. */
    fun cached(context: Context): Map<String, Day> {
        val p = prefs(context)
        if (p.getString("group", "") != Settings(context).scheduleGroup) return emptyMap()
        return try {
            val o = JSONObject(p.getString("days", "{}")!!)
            o.keys().asSequence().map { k -> load(o.getJSONObject(k)) }.associateBy { it.date }
        } catch (_: Exception) { emptyMap() }
    }

    /**
     * Downloads the schedule unless tried within [maxAgeMs]. Keeps today and tomorrow.
     * Returns what changed, for the alerts. Blocking: call off the main thread.
     */
    @Synchronized
    fun refresh(context: Context, maxAgeMs: Long = 15 * 60000L): Change {
        val group = Settings(context).scheduleGroup
        if (!validGroup(group)) return Change.NONE
        val p = prefs(context)
        val same = p.getString("group", "") == group
        val now = System.currentTimeMillis()
        if (same && now - p.getLong("tried", 0) in 0 until maxAgeMs) return Change.NONE
        p.edit().putLong("tried", now).apply()
        val fresh = try {
            parse(Station.http(URL + URLEncoder.encode(group, "UTF-8"), 11000, mapOf("Accept" to "application/json")), group)
        } catch (_: Exception) { return Change.NONE }
        val today = dateOf(0, now)
        val tomorrow = dateOf(1, now)
        if (fresh.none { it.date == today }) return Change.NONE
        val before = if (same) cached(context) else emptyMap()
        val days = fresh.filter { it.date == today || it.date == tomorrow }.associateBy { it.date }
        val json = JSONObject()
        days.forEach { (k, v) -> json.put(k, store(v)) }
        p.edit().putString("group", group).putString("days", json.toString()).apply()
        if (!same) return Change.NONE // a first load or another queue: nothing to announce
        return when {
            days[tomorrow] != null && before[tomorrow] == null -> Change.PUBLISHED
            days.any { (k, v) -> before[k] != null && before[k]!!.off != v.off } -> Change.CHANGED
            else -> Change.NONE
        }
    }

    /** The page's /schedule: the cached days in the utility's format, an empty list when nothing is cached. */
    fun pageJson(context: Context): String {
        val group = Settings(context).scheduleGroup
        return JSONArray(cached(context).values.map { it.json(group) }).toString()
    }

    /** Whether a planned outage is on now; null without today's schedule. */
    fun outageNow(context: Context, now: Long = System.currentTimeMillis()): Boolean? {
        val day = cached(context)[dateOf(0, now)] ?: return null
        return day.off.any { now >= at(0, it.first, now) && now < at(0, it.last + 1, now) }
    }

    /** The next planned outage that starts after [now], today or tomorrow: start and end in epoch ms. */
    fun nextOutage(context: Context, now: Long = System.currentTimeMillis()): Pair<Long, Long>? {
        val days = cached(context)
        var previousEnd = -1L
        for (offset in 0..1) {
            val day = days[dateOf(offset, now)] ?: continue
            for (r in day.off) {
                val start = at(offset, r.first, now)
                val end = at(offset, r.last + 1, now)
                // An outage running on past midnight is one outage, not a new one at 00:00.
                if (start > now && start != previousEnd) return start to end
                previousEnd = end
            }
        }
        return null
    }
}
