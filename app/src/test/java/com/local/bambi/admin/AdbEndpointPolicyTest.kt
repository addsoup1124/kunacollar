package com.local.bambi.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本机无线调试端点规则（issue #5）：配对 / 连接一律走 localhost:<port>。
 * 端口来源：手动输入的 IP:端口、只填端口、或无线调试界面显示的「IP 地址和端口」。
 */
class AdbEndpointPolicyTest {

    @Test
    fun parsesIpAndHostEndpoints() {
        assertEquals(AdbEndpointPolicy.Endpoint("192.168.1.5", 45145), AdbEndpointPolicy.parse("192.168.1.5:45145"))
        assertEquals(AdbEndpointPolicy.Endpoint("localhost", 45145), AdbEndpointPolicy.parse("localhost:45145"))
        assertEquals(AdbEndpointPolicy.Endpoint("::1", 45145), AdbEndpointPolicy.parse("[::1]:45145"))
        assertEquals(AdbEndpointPolicy.Endpoint("10.0.0.2", 37123), AdbEndpointPolicy.parse("  10.0.0.2:37123  "))
    }

    @Test
    fun barePortMeansLoopback() {
        assertEquals(AdbEndpointPolicy.Endpoint("localhost", 45145), AdbEndpointPolicy.parse("45145"))
        assertEquals(AdbEndpointPolicy.Endpoint("localhost", 1), AdbEndpointPolicy.parse(" 1 "))
        assertEquals(AdbEndpointPolicy.Endpoint("localhost", 65535), AdbEndpointPolicy.parse("65535"))
        assertNull(AdbEndpointPolicy.parse("0"))
        assertNull(AdbEndpointPolicy.parse("65536"))
        assertNull(AdbEndpointPolicy.parse("70000"))
    }

    @Test
    fun rejectsBadManualInput() {
        assertNull(AdbEndpointPolicy.parse(null))
        assertNull(AdbEndpointPolicy.parse(""))
        assertNull(AdbEndpointPolicy.parse("   "))
        assertNull(AdbEndpointPolicy.parse("192.168.1.5"))
        assertNull(AdbEndpointPolicy.parse("192.168.1.5:"))
        assertNull(AdbEndpointPolicy.parse("192.168.1.5:abc"))
        assertNull(AdbEndpointPolicy.parse("192.168.1.5:0"))
        assertNull(AdbEndpointPolicy.parse("192.168.1.5:65536"))
        assertNull(AdbEndpointPolicy.parse("192.168.1.5:45145:1"))
        assertNull(AdbEndpointPolicy.parse("local host:45145"))
        assertNull(AdbEndpointPolicy.parse(":45145"))
        assertNull(AdbEndpointPolicy.parse("[::1]45145"))
        assertNull(AdbEndpointPolicy.parse("[]:45145"))
    }

    @Test
    fun loopbackEndpointFormatting() {
        val ep = AdbEndpointPolicy.loopback(45145)
        assertEquals("localhost", ep.host)
        assertEquals(45145, ep.port)
        assertEquals("localhost:45145", AdbEndpointPolicy.format(ep))
        assertTrue(AdbEndpointPolicy.LOOPBACK_CANDIDATES.contains("localhost"))
        assertTrue(AdbEndpointPolicy.LOOPBACK_CANDIDATES.contains("127.0.0.1"))
        assertEquals("localhost", AdbEndpointPolicy.LOOPBACK_CANDIDATES.first())
    }

    @Test
    fun extractsPortFromWirelessDebuggingScreenTexts() {
        // AOSP 英文 / 中文 / 德语 / 葡语 / 日语界面上的「IP 地址和端口」一行
        assertEquals(45145, AdbEndpointPolicy.portFromText("192.168.1.5:45145"))
        assertEquals(45145, AdbEndpointPolicy.portFromText("IP address & Port 192.168.1.5:45145"))
        assertEquals(37123, AdbEndpointPolicy.portFromText("IP 地址和端口 10.0.0.2:37123"))
        assertEquals(41234, AdbEndpointPolicy.portFromText("IP-Adresse und Port: 172.16.0.9:41234"))
        assertEquals(41234, AdbEndpointPolicy.portFromText("Endereço IP e porta: 172.16.0.9:41234"))
        assertEquals(37123, AdbEndpointPolicy.portFromText("IP アドレスとポート 192.168.0.8:37123"))
        // 配对码弹窗里显示的配对端口
        assertEquals(38421, AdbEndpointPolicy.portFromText("Wi-Fi 配对码 123456\nIP 地址和端口 192.168.1.5:38421"))
        // IPv6、localhost 形式
        assertEquals(37123, AdbEndpointPolicy.portFromText("[fe80::1]:37123"))
        assertEquals(37123, AdbEndpointPolicy.portFromText("IP アドレスとポート [fe80::1%wlan0]:37123"))
        assertEquals(45145, AdbEndpointPolicy.portFromText("localhost:45145"))
    }

    @Test
    fun doesNotMistakeNonEndpointsForPorts() {
        assertNull(AdbEndpointPolicy.portFromText(null))
        assertNull(AdbEndpointPolicy.portFromText(""))
        assertNull(AdbEndpointPolicy.portFromText("12:30"))
        assertNull(AdbEndpointPolicy.portFromText("1.2.3:80"))
        assertNull(AdbEndpointPolicy.portFromText("999.168.1.5:45145"))
        assertNull(AdbEndpointPolicy.portFromText("192.168.1.5:0"))
        assertNull(AdbEndpointPolicy.portFromText("192.168.1.5:70000"))
        assertNull(AdbEndpointPolicy.portFromText("1.2.3.4.5:80"))
        assertNull(AdbEndpointPolicy.portFromText("version 7.4.9"))
        assertNull(AdbEndpointPolicy.portFromText("123456"))
        assertNull(AdbEndpointPolicy.portFromText("No address here"))
    }

    @Test
    fun portFromTextsFindsFirstValidEndpoint() {
        val texts = listOf("无线调试", "Wi-Fi 配对码", "123456", "IP 地址和端口", "192.168.1.5:38421", "已配对设备")
        assertEquals(38421, AdbEndpointPolicy.portFromTexts(texts))
        assertNull(AdbEndpointPolicy.portFromTexts(listOf("无线调试", "使用配对码配对设备", "已配对设备")))
    }
}
