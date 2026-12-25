package com.local.bambi.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WirelessAdbEndpointTest {

    @Test
    fun parseEndpoint_acceptsValidIpv4Ipv6AndHostname() {
        assertEquals(
            WirelessAdb.Endpoint("127.0.0.1", 5555),
            WirelessAdb.parseEndpoint("127.0.0.1:5555"),
        )
        assertEquals(
            WirelessAdb.Endpoint("192.0.2.10", 39617),
            WirelessAdb.parseEndpoint("  192.0.2.10:39617  "),
        )
        assertEquals(
            WirelessAdb.Endpoint("::1", 40123),
            WirelessAdb.parseEndpoint("[::1]:40123"),
        )
        assertEquals(
            WirelessAdb.Endpoint("localhost", 65535),
            WirelessAdb.parseEndpoint("localhost:65535"),
        )
    }

    @Test
    fun parseEndpoint_rejectsInvalidValues() {
        assertNull(WirelessAdb.parseEndpoint(null))
        assertNull(WirelessAdb.parseEndpoint(""))
        assertNull(WirelessAdb.parseEndpoint("127.0.0.1"))
        assertNull(WirelessAdb.parseEndpoint(":5555"))
        assertNull(WirelessAdb.parseEndpoint("127.0.0.1:0"))
        assertNull(WirelessAdb.parseEndpoint("127.0.0.1:65536"))
        assertNull(WirelessAdb.parseEndpoint("127.0.0.1:-1"))
        assertNull(WirelessAdb.parseEndpoint("127.0.0.1:abc"))
        assertNull(WirelessAdb.parseEndpoint("bad host:5555"))
        assertNull(WirelessAdb.parseEndpoint("[]:5555"))
        assertNull(WirelessAdb.parseEndpoint("[::1]"))
        assertNull(WirelessAdb.parseEndpoint("[::1]5555"))
    }
}
