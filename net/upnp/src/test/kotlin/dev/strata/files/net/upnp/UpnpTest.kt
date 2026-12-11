package dev.strata.files.net.upnp

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UpnpTest {
    private val server = MockWebServer()
    private val upnp = Upnp()

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private val description = """<?xml version="1.0"?>
        <root xmlns="urn:schemas-upnp-org:device-1-0">
          <device>
            <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
            <friendlyName>Living room TV</friendlyName>
            <manufacturer>Acme</manufacturer>
            <modelName>Panel 55</modelName>
            <UDN>uuid:1234</UDN>
            <serviceList>
              <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/rc/control</controlURL></service>
              <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>avt/control</controlURL></service>
            </serviceList>
          </device>
        </root>"""

    @Test fun parsesDescriptionAndResolvesUrls() {
        val r = Upnp.parseDescription(description, "http://192.168.1.50:49152/desc/device.xml")!!
        assertEquals("Living room TV", r.name)
        assertEquals("uuid:1234", r.id)
        assertEquals("http://192.168.1.50:49152/desc/avt/control", r.avTransportControl)
        assertEquals("http://192.168.1.50:49152/rc/control", r.renderingControl)
    }

    @Test fun nonRendererIsIgnored() {
        val xml = """<root><device><friendlyName>Router</friendlyName><serviceList>
            <service><serviceType>urn:schemas-upnp-org:service:WANIPConnection:1</serviceType><controlURL>/x</controlURL></service>
            </serviceList></device></root>"""
        assertNull(Upnp.parseDescription(xml, "http://10.0.0.1/"))
    }

    @Test fun doctypeIsRefused() {
        val evil = """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]><root>&x;</root>"""
        assertTrue(runCatching { Upnp.parseDescription(evil, "http://10.0.0.1/") }.isFailure)
    }

    @Test fun ssdpResponseParsing() {
        val h = Upnp.parseSsdp("HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLOCATION: http://192.168.1.50:49152/desc.xml\r\nST: urn:x\r\n\r\n")!!
        assertEquals("http://192.168.1.50:49152/desc.xml", h["location"])
        assertNull(Upnp.parseSsdp("M-SEARCH * HTTP/1.1\r\n"))
    }

    @Test fun setUriAndPlaySendSoap() = runTest {
        val r = Renderer("id", "TV", null, null, server.url("/avt").toString(), server.url("/rc").toString())
        server.enqueue(MockResponse.Builder().body("<ok/>").build())
        server.enqueue(MockResponse.Builder().body("<ok/>").build())
        upnp.setUri(r, "http://192.168.1.2:4000/tok/a&b.mp4", "Trip <1>", "video/mp4")
        upnp.play(r)
        val set = server.takeRequest()
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"", set.headers["SOAPACTION"])
        val body = set.body!!.utf8()
        assertTrue(body.contains("<CurrentURI>http://192.168.1.2:4000/tok/a&amp;b.mp4</CurrentURI>"))
        assertTrue(body.contains("Trip &amp;lt;1&amp;gt;")) // DIDL is escaped once more inside the SOAP argument
        assertTrue(server.takeRequest().body!!.utf8().contains("<u:Play"))
    }

    @Test fun positionAndStateAreParsed() = runTest {
        val r = Renderer("id", "TV", null, null, server.url("/avt").toString(), null)
        server.enqueue(MockResponse.Builder().body("<s:Envelope><s:Body><u:GetPositionInfoResponse><RelTime>0:12:04</RelTime><TrackDuration>0:31:40.500</TrackDuration></u:GetPositionInfoResponse></s:Body></s:Envelope>").build())
        server.enqueue(MockResponse.Builder().body("<r><CurrentTransportState>PAUSED_PLAYBACK</CurrentTransportState></r>").build())
        val p = upnp.position(r)
        assertEquals(724_000L, p.positionMs)
        assertEquals(1_900_500L, p.durationMs)
        assertEquals(TransportState.PAUSED, upnp.state(r))
    }

    @Test fun soapFaultBecomesReadableError() = runTest {
        val r = Renderer("id", "TV", null, null, server.url("/avt").toString(), null)
        server.enqueue(MockResponse.Builder().code(500).body("<s:Fault><detail><UPnPError><errorCode>714</errorCode><errorDescription>Illegal MIME-type</errorDescription></UPnPError></detail></s:Fault>").build())
        val e = assertThrows(UpnpException::class.java) { kotlinx.coroutines.runBlocking { upnp.play(r) } }
        assertTrue(e.message!!.contains("Illegal MIME-type"))
    }

    @Test fun timeFormatting() {
        assertEquals("1:02:03", Upnp.formatTime(3_723_000))
        assertEquals(0L, Upnp.parseTime("NOT_IMPLEMENTED"))
    }

    @Test fun resolvesControlUrlsLikeABrowser() {
        assertEquals("http://10.0.0.5:8080/rc/control", Upnp.resolve("http://10.0.0.5:8080/desc.xml", "/rc/control"))
        assertEquals("http://10.0.0.5:8080/dev/rc", Upnp.resolve("http://10.0.0.5:8080/dev/desc.xml", "rc"))
        assertEquals("http://10.0.0.5:8080/rc", Upnp.resolve("http://10.0.0.5:8080", "rc"))
        assertEquals("http://other:1/x", Upnp.resolve("http://10.0.0.5:8080/desc.xml", "http://other:1/x"))
    }
}
