package ua.ppsmonitor

import android.content.Context
import android.os.SystemClock
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Optional: shares the station's readings with other devices in the ESP32's format, so a phone that
 * holds the Bluetooth link can stand in for an ESP32. A wall dashboard, another phone with this app
 * (as its ESP32 address, e.g. `192.0.2.42:8765`) or a script can then read the station.
 *
 * Read only: GET /status and /power-history, nothing else. Runs inside [MonitorService] while
 * "share on the network" is on. Like the ESP32, readings speed up to one per second while
 * someone polls /status, and fall back to the background interval when they stop.
 */
object LanServer {
    const val PORT = 8765
    /** Keep one reading per second while /status was requested within this time. */
    private const val LIVE_MS = 90_000L
    private const val MAX_HEADER_LINES = 64

    private var socket: ServerSocket? = null
    private var expiry: ScheduledFuture<*>? = null
    private val workers = Executors.newFixedThreadPool(4)
    private val timer = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var lastStatus = 0L
    private var live = false

    /** Starts or stops the server to match the setting. */
    @Synchronized fun sync(context: Context) = if (Settings(context).lanShare) start() else stop()

    @Synchronized private fun start() {
        if (socket != null) return
        val s = try {
            ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(PORT)) }
        } catch (_: Exception) { return } // port taken: stay off rather than fail the service
        socket = s
        Thread({ accept(s) }, "lan-server").apply { isDaemon = true; start() }
        expiry = timer.scheduleWithFixedDelay({ expire() }, 15, 15, TimeUnit.SECONDS)
    }

    @Synchronized fun stop() {
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        expiry?.cancel(false); expiry = null
        if (live) { live = false; Station.release("lan") }
    }

    private fun accept(s: ServerSocket) {
        while (!s.isClosed) {
            val client = try { s.accept() } catch (_: Exception) { break }
            try { workers.execute { handle(client) } } catch (_: Exception) { client.close() }
        }
    }

    private fun handle(client: Socket) = client.use { c ->
        try {
            c.soTimeout = 5000
            val reader = BufferedReader(InputStreamReader(c.getInputStream(), Charsets.US_ASCII))
            val line = reader.readLine() ?: return@use
            for (i in 0 until MAX_HEADER_LINES) { if (reader.readLine().isNullOrEmpty()) break } // headers are not needed
            val (code, body) = respond(route(line))
            val bytes = body.toByteArray(Charsets.UTF_8)
            val type = if (code == 200) "application/json" else "text/plain"
            val head = "HTTP/1.1 $code ${reason(code)}\r\nContent-Type: $type; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\nAccess-Control-Allow-Origin: *\r\n" +
                "Connection: close\r\n\r\n"
            c.getOutputStream().apply {
                write(head.toByteArray(Charsets.US_ASCII))
                if (!line.startsWith("HEAD ")) write(bytes)
                flush()
            }
        } catch (_: Exception) { /* client went away or timed out */ }
    }

    private fun respond(route: Route): Pair<Int, String> = when (route) {
        Route.STATUS -> {
            markLive()
            try { 200 to Station.statusJson() } catch (_: Exception) { 503 to "station unavailable" }
        }
        Route.HISTORY -> try { 200 to Station.historyJson() } catch (_: Exception) { 503 to "history unavailable" }
        Route.METHOD -> 405 to "GET only"
        Route.NONE -> 404 to "not found"
    }

    enum class Route { STATUS, HISTORY, METHOD, NONE }

    /** "GET /status HTTP/1.1" → [Route.STATUS]. Free of Android types for the unit test. */
    fun route(requestLine: String): Route {
        val parts = requestLine.trim().split(' ')
        if (parts.size < 2) return Route.NONE
        if (parts[0] != "GET" && parts[0] != "HEAD") return Route.METHOD
        return when (parts[1].substringBefore('?').trimEnd('/')) {
            "/status" -> Route.STATUS
            "/power-history" -> Route.HISTORY
            else -> Route.NONE
        }
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; else -> "Service Unavailable"
    }

    private fun markLive() {
        lastStatus = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (!live && socket != null) { live = true; Station.acquire("lan") }
        }
    }

    private fun expire() = synchronized(this) {
        if (live && SystemClock.elapsedRealtime() - lastStatus > LIVE_MS) { live = false; Station.release("lan") }
    }

    /** This device's IPv4 addresses (Wi-Fi, Ethernet, VPNs such as Tailscale), for the settings note. */
    fun addresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
    } catch (_: Exception) { emptyList() }
}
