package dev.strata.files.net.upnp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException

/** A DLNA/UPnP media renderer (TV, speaker) found on the network. */
data class Renderer(
    val id: String,
    val name: String,
    val manufacturer: String?,
    val model: String?,
    val avTransportControl: String,
    val renderingControl: String?,
    /** Protocols from ConnectionManager, when known; empty means "try and see". */
    val sinkProtocols: List<String> = emptyList(),
)

data class PositionInfo(val positionMs: Long, val durationMs: Long)

enum class TransportState { PLAYING, PAUSED, STOPPED, TRANSITIONING, NO_MEDIA, UNKNOWN }

class UpnpException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Finds renderers with SSDP and drives them with the AVTransport SOAP service.
 * Everything blocks; call from [Dispatchers.IO] (the suspend functions here already do).
 */
class Upnp(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build(),
) {
    /**
     * Sends M-SEARCH from [localAddress] and collects renderers that answer within [timeoutMs].
     * Answers are parsed as they arrive; [onFound] sees each new renderer once.
     */
    suspend fun discover(localAddress: InetAddress, timeoutMs: Long = 4000, onFound: (Renderer) -> Unit = {}): List<Renderer> =
        withContext(Dispatchers.IO) {
            val found = LinkedHashMap<String, Renderer>()
            val seenLocations = HashSet<String>()
            MulticastSocket(InetSocketAddress(localAddress, 0)).use { socket ->
                socket.soTimeout = 500
                val group = InetAddress.getByName(SSDP_HOST)
                for (st in listOf(ST_RENDERER, ST_AVTRANSPORT)) {
                    val msg = mSearch(st).toByteArray(Charsets.US_ASCII)
                    socket.send(DatagramPacket(msg, msg.size, group, SSDP_PORT))
                }
                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < deadline) {
                    currentCoroutineContext().ensureActive()
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val headers = parseSsdp(String(packet.data, 0, packet.length, Charsets.UTF_8)) ?: continue
                    val location = headers["location"] ?: continue
                    // Only follow description URLs on the host that answered (no redirect elsewhere).
                    val locHost = runCatching { URI(location).host }.getOrNull() ?: continue
                    if (InetAddress.getByName(locHost) != packet.address) continue
                    if (!seenLocations.add(location)) continue
                    val r = runCatching { describe(location) }.getOrNull() ?: continue
                    if (found.putIfAbsent(r.id, r) == null) onFound(r)
                }
            }
            found.values.toList()
        }

    /** Fetches and parses a device description; null if it is not a renderer with AVTransport. */
    fun describe(location: String): Renderer? {
        val xml = client.newCall(Request.Builder().url(location).build()).execute().use { r ->
            if (!r.isSuccessful) return null
            r.body.string()
        }
        return parseDescription(xml, location)
    }

    // ---- AVTransport ----

    suspend fun setUri(r: Renderer, uri: String, title: String, mime: String) {
        val meta = didl(uri, title, mime)
        soap(r.avTransportControl, AVT, "SetAVTransportURI", "<CurrentURI>${xmlEscape(uri)}</CurrentURI><CurrentURIMetaData>${xmlEscape(meta)}</CurrentURIMetaData>")
    }

    suspend fun play(r: Renderer) { soap(r.avTransportControl, AVT, "Play", "<Speed>1</Speed>") }
    suspend fun pause(r: Renderer) { soap(r.avTransportControl, AVT, "Pause", "") }
    suspend fun stop(r: Renderer) { soap(r.avTransportControl, AVT, "Stop", "") }

    suspend fun seek(r: Renderer, positionMs: Long) {
        soap(r.avTransportControl, AVT, "Seek", "<Unit>REL_TIME</Unit><Target>${formatTime(positionMs)}</Target>")
    }

    suspend fun position(r: Renderer): PositionInfo {
        val resp = soap(r.avTransportControl, AVT, "GetPositionInfo", "")
        return PositionInfo(parseTime(tag(resp, "RelTime")), parseTime(tag(resp, "TrackDuration")))
    }

    suspend fun state(r: Renderer): TransportState {
        val resp = soap(r.avTransportControl, AVT, "GetTransportInfo", "")
        return when (tag(resp, "CurrentTransportState")) {
            "PLAYING" -> TransportState.PLAYING
            "PAUSED_PLAYBACK", "PAUSED_RECORDING" -> TransportState.PAUSED
            "STOPPED" -> TransportState.STOPPED
            "TRANSITIONING" -> TransportState.TRANSITIONING
            "NO_MEDIA_PRESENT" -> TransportState.NO_MEDIA
            else -> TransportState.UNKNOWN
        }
    }

    suspend fun setVolume(r: Renderer, percent: Int) {
        val control = r.renderingControl ?: return
        soap(control, RC, "SetVolume", "<Channel>Master</Channel><DesiredVolume>${percent.coerceIn(0, 100)}</DesiredVolume>")
    }

    private suspend fun soap(controlUrl: String, service: String, action: String, args: String): String = withContext(Dispatchers.IO) {
        val body = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">""" +
            """<s:Body><u:$action xmlns:u="$service"><InstanceID>0</InstanceID>$args</u:$action></s:Body></s:Envelope>"""
        val req = Request.Builder().url(controlUrl)
            .header("SOAPACTION", "\"$service#$action\"")
            .post(body.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                val text = resp.body.string()
                if (!resp.isSuccessful) {
                    val desc = tag(text, "errorDescription").ifEmpty { "HTTP ${resp.code}" }
                    throw UpnpException("The TV refused $action: $desc")
                }
                text
            }
        } catch (e: UpnpException) {
            throw e
        } catch (e: IOException) {
            throw UpnpException("Lost contact with the TV: ${e.message ?: "network error"}", e)
        }
    }

    companion object {
        const val SSDP_HOST = "239.255.255.250"
        const val SSDP_PORT = 1900
        const val ST_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
        const val ST_AVTRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
        const val AVT = "urn:schemas-upnp-org:service:AVTransport:1"
        const val RC = "urn:schemas-upnp-org:service:RenderingControl:1"

        fun mSearch(st: String) = "M-SEARCH * HTTP/1.1\r\nHOST: $SSDP_HOST:$SSDP_PORT\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\n\r\n"

        /** Headers of an SSDP response (lower-case keys), or null if it is not one. */
        fun parseSsdp(text: String): Map<String, String>? {
            val lines = text.split("\r\n", "\n")
            if (!lines.first().startsWith("HTTP/1.1 200") && !lines.first().startsWith("NOTIFY")) return null
            return lines.drop(1).mapNotNull { l ->
                val i = l.indexOf(':')
                if (i <= 0) null else l.substring(0, i).trim().lowercase() to l.substring(i + 1).trim()
            }.toMap()
        }

        fun parseDescription(xml: String, location: String): Renderer? {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                // No external entities or DTDs from devices on the network.
                trySetFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                trySetFeature("http://xml.org/sax/features/external-general-entities", false)
                isExpandEntityReferences = false
            }
            val doc = factory.newDocumentBuilder().parse(xml.byteInputStream())
            val root = doc.documentElement
            val base = root.child("URLBase")?.textContent?.trim()?.takeIf { it.isNotEmpty() } ?: location
            val devices = root.getElementsByTagName("device")
            for (i in 0 until devices.length) {
                val dev = devices.item(i) as Element
                val services = dev.child("serviceList")?.children("service").orEmpty()
                fun control(type: String) = services.firstOrNull { it.child("serviceType")?.textContent?.trim()?.startsWith(type) == true }
                    ?.child("controlURL")?.textContent?.trim()?.let { resolve(base, it) }
                val avt = control("urn:schemas-upnp-org:service:AVTransport") ?: continue
                return Renderer(
                    id = dev.child("UDN")?.textContent?.trim() ?: location,
                    name = dev.child("friendlyName")?.textContent?.trim()?.ifEmpty { null } ?: "Unnamed device",
                    manufacturer = dev.child("manufacturer")?.textContent?.trim(),
                    model = dev.child("modelName")?.textContent?.trim(),
                    avTransportControl = avt,
                    renderingControl = control("urn:schemas-upnp-org:service:RenderingControl"),
                )
            }
            return null
        }

        fun resolve(base: String, path: String): String {
            val b = URI(base)
            // URI.resolve would glue a relative path straight onto the authority when the base has no path.
            val root = if (b.rawPath.isNullOrEmpty()) URI(b.scheme, b.rawAuthority, "/", null, null) else b
            return root.resolve(path).toString()
        }

        /** Minimal DIDL-Lite so renderers know the title and type of what they play. */
        fun didl(uri: String, title: String, mime: String): String {
            val cls = when {
                mime.startsWith("video/") -> "object.item.videoItem"
                mime.startsWith("audio/") -> "object.item.audioItem.musicTrack"
                mime.startsWith("image/") -> "object.item.imageItem.photo"
                else -> "object.item"
            }
            return """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" """ +
                """xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="0" parentID="-1" restricted="1">""" +
                "<dc:title>${xmlEscape(title)}</dc:title><upnp:class>$cls</upnp:class>" +
                """<res protocolInfo="http-get:*:${xmlEscape(mime)}:*">${xmlEscape(uri)}</res></item></DIDL-Lite>"""
        }

        fun xmlEscape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

        fun formatTime(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
        }

        /** "1:02:03", "0:00:05.500" or "NOT_IMPLEMENTED" -> milliseconds (0 when unknown). */
        fun parseTime(t: String): Long {
            val parts = t.trim().split(':')
            if (parts.size != 3) return 0
            val h = parts[0].toLongOrNull() ?: return 0
            val m = parts[1].toLongOrNull() ?: return 0
            val sec = parts[2].toDoubleOrNull() ?: return 0
            return h * 3_600_000 + m * 60_000 + (sec * 1000).toLong()
        }

        /** Text of the first element named [name] (namespace prefix ignored), or "". */
        fun tag(xml: String, name: String): String =
            Regex("<(?:\\w+:)?$name(?:\\s[^>]*)?>([^<]*)</(?:\\w+:)?$name>").find(xml)?.groupValues?.get(1)?.let(::xmlUnescape).orEmpty()

        private fun xmlUnescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

        private fun Element.child(name: String): Element? {
            val nodes = childNodes
            for (i in 0 until nodes.length) {
                val n = nodes.item(i)
                if (n.nodeType == Node.ELEMENT_NODE && (n.nodeName == name || n.nodeName.endsWith(":$name"))) return n as Element
            }
            return null
        }

        private fun Element.children(name: String): List<Element> {
            val out = mutableListOf<Element>()
            val nodes = childNodes
            for (i in 0 until nodes.length) {
                val n = nodes.item(i)
                if (n.nodeType == Node.ELEMENT_NODE && (n.nodeName == name || n.nodeName.endsWith(":$name"))) out += n as Element
            }
            return out
        }
    }
}

/** Sets a parser feature; parsers that don't know it reject it, and then the other hardening settings still apply. */
private fun DocumentBuilderFactory.trySetFeature(name: String, value: Boolean) {
    try {
        setFeature(name, value)
    } catch (_: ParserConfigurationException) {
        // feature not supported by this parser
    }
}
