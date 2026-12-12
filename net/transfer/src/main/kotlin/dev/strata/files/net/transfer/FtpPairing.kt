package dev.strata.files.net.transfer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket

/** What a phone running the FTP server hands to a paired phone: enough to log in, nothing more. */
data class SharedLogin(val port: Int, val username: String, val password: String, val folderName: String, val writable: Boolean) {
    override fun toString() = "SharedLogin(port=$port, user=$username, folder=$folderName, writable=$writable)"
}

/**
 * Lets another phone running Strata Files connect to this phone's FTP server without typing an address or
 * password. Same key agreement and 4-digit code as file transfer (see [Protocol]), under its own protocol
 * name so the two can't be confused. The server phone's owner allows the request only when both screens show
 * the same code; then the login travels inside the encrypted channel.
 */
private const val PAIR_MAGIC = "STRATA-FTP-PAIR/1"
private const val T_LOGIN = 1
private const val T_DENIED = 2

/** A peer that doesn't finish the key exchange in this time isn't a working Strata Files. */
internal const val HANDSHAKE_TIMEOUT_MS = 10_000

object FtpPairingServer {
    /**
     * Answers one pairing request on [socket]. [approve] asks this phone's user (code, requesting phone);
     * [login] is read only after approval, so a stopped server sends a refusal instead.
     */
    suspend fun serve(socket: Socket, myName: String, login: () -> SharedLogin?, approve: suspend (code: String, peerName: String) -> Boolean) =
        withContext(Dispatchers.IO) {
            socket.use { s ->
                // The handshake is quick; nothing is read from the peer while this phone's user decides.
                s.soTimeout = HANDSHAKE_TIMEOUT_MS
                val input = DataInputStream(s.getInputStream().buffered())
                val output = DataOutputStream(s.getOutputStream().buffered())
                val keys = Protocol.handshake(input, output, myName, isSender = true, magic = PAIR_MAGIC)
                val ch = SecureChannel(input, output, keys)
                val creds = if (approve(keys.code, keys.peerName)) login() else null
                if (creds == null) ch.send(T_DENIED, ByteArray(0)) else ch.send(T_LOGIN, encode(creds))
                ch.flush()
            }
        }
}

object FtpPairingClient {
    /**
     * Asks the server phone on [socket] for its FTP login. [confirm] shows this phone's user the code, to
     * check against the server's screen; false (codes differ, or cancelled) returns null.
     * Throws [TransferException] when the server's owner refuses.
     */
    suspend fun request(socket: Socket, myName: String, confirm: suspend (code: String, serverName: String) -> Boolean): SharedLogin? =
        withContext(Dispatchers.IO) {
            socket.use { s ->
                s.soTimeout = HANDSHAKE_TIMEOUT_MS
                val input = DataInputStream(s.getInputStream().buffered())
                val output = DataOutputStream(s.getOutputStream().buffered())
                val keys = Protocol.handshake(input, output, myName, isSender = false, magic = PAIR_MAGIC)
                if (!confirm(keys.code, keys.peerName)) return@withContext null
                // The answer comes once the server phone's user decides: allow them the prompt's time.
                s.soTimeout = PROMPT_TIMEOUT_MS
                val (type, payload) = SecureChannel(input, output, keys).receive()
                when (type) {
                    T_LOGIN -> decode(payload)
                    T_DENIED -> throw TransferException("${keys.peerName} didn't allow this phone")
                    else -> throw TransferException("Unexpected message from the other device")
                }
            }
        }
}

private fun encode(l: SharedLogin): ByteArray = ByteArrayOutputStream().also { bos ->
    DataOutputStream(bos).use { d ->
        d.writeInt(l.port); d.writeUTF(l.username); d.writeUTF(l.password); d.writeUTF(l.folderName); d.writeBoolean(l.writable)
    }
}.toByteArray()

private fun decode(b: ByteArray): SharedLogin = DataInputStream(ByteArrayInputStream(b)).use { d ->
    val port = d.readInt()
    if (port !in 1..65535) throw TransferException("Bad reply from the other device")
    SharedLogin(port, d.readUTF(), d.readUTF(), d.readUTF(), d.readBoolean())
}
