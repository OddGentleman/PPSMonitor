package ua.ppsmonitor

import org.junit.Assert.assertEquals
import org.junit.Test

class LanServerTest {
    @Test fun statusAndHistory() {
        assertEquals(LanServer.Route.STATUS, LanServer.route("GET /status HTTP/1.1"))
        assertEquals(LanServer.Route.STATUS, LanServer.route("GET /status/ HTTP/1.1"))
        assertEquals(LanServer.Route.STATUS, LanServer.route("GET /status?t=1 HTTP/1.0"))
        assertEquals(LanServer.Route.STATUS, LanServer.route("HEAD /status HTTP/1.1"))
        assertEquals(LanServer.Route.HISTORY, LanServer.route("GET /power-history HTTP/1.1"))
    }

    @Test fun readOnly() {
        assertEquals(LanServer.Route.METHOD, LanServer.route("POST /status HTTP/1.1"))
        assertEquals(LanServer.Route.METHOD, LanServer.route("PUT /status HTTP/1.1"))
    }

    @Test fun nothingElse() {
        assertEquals(LanServer.Route.NONE, LanServer.route("GET / HTTP/1.1"))
        assertEquals(LanServer.Route.NONE, LanServer.route("GET /schedule HTTP/1.1"))
        assertEquals(LanServer.Route.NONE, LanServer.route("GET /../status HTTP/1.1"))
        assertEquals(LanServer.Route.NONE, LanServer.route("garbage"))
        assertEquals(LanServer.Route.NONE, LanServer.route(""))
    }
}
