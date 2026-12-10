package dev.strata.files.net

import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.VfsProvider
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException

/** Base for network backends: resolves a path's authority to a saved [RemoteLocation]. */
abstract class RemoteFileSystem(
    protected val registry: LocationRegistry,
    protected val trustPrompt: TrustPrompt,
) : VfsProvider, AutoCloseable {
    abstract val protocol: Protocol
    final override val scheme: String get() = protocol.scheme

    protected fun location(path: VfsPath): RemoteLocation {
        require(path.scheme == scheme) { "not a ${protocol.label} path: $path" }
        return registry.location(path.authority) ?: throw VfsException("This network location no longer exists")
    }

    /** Trust decisions for one connection to a saved location; accepted identities are saved. */
    protected fun trustFor(location: RemoteLocation): TrustCheck =
        TrustCheck(location, trustPrompt) { kind, fp -> registry.rememberPin(location.id, kind, fp) }

    /**
     * Connects with settings that are not saved yet, lists the root and disconnects.
     * Returns the location with any host key or certificate the user accepted pinned.
     */
    abstract fun testConnection(location: RemoteLocation, secret: Secret): RemoteLocation

    /** Drops pooled connections for a location, e.g. after its settings changed. */
    abstract fun disconnect(locationId: String)

    /** Same server and same backend: only then can a server-side move work. */
    protected fun sameLocation(a: VfsPath, b: VfsPath) = a.scheme == b.scheme && a.authority == b.authority

    override fun close() {}
}

/** Short, plain messages for network failures. */
object NetErrors {
    fun connect(host: String, e: Throwable): VfsException = when (e) {
        is VfsException -> e
        is UnknownHostException -> VfsException("Can't find server “$host”", e)
        is ConnectException -> VfsException("Can't connect to $host (refused or offline)", e)
        is NoRouteToHostException -> VfsException("Can't reach $host", e)
        is SocketTimeoutException -> VfsException("$host is not responding", e)
        is SSLException -> VfsException("Secure connection to $host failed", e)
        else -> VfsException("Can't connect to $host: ${e.message ?: e.javaClass.simpleName}", e)
    }

    fun io(host: String, e: Throwable): VfsException = when (e) {
        is VfsException -> e
        is SocketTimeoutException, is InterruptedIOException -> VfsException("$host is not responding", e)
        is UnknownHostException, is ConnectException, is NoRouteToHostException, is SSLException -> connect(host, e)
        else -> VfsException("Connection to $host failed: ${e.message ?: e.javaClass.simpleName}", e)
    }

    /** `/a/b` style server path joined from a root folder and a VFS path. */
    fun join(root: String, path: VfsPath): String {
        val base = "/" + root.trim().trim('/')
        return when {
            path.isRoot -> base
            base == "/" -> path.path
            else -> base + path.path
        }
    }
}

/** Input stream that runs [onClose] exactly once with whether the stream was read to the end. */
open class CloseHookInputStream(input: InputStream, private val onClose: (complete: Boolean) -> Unit) : FilterInputStream(input) {
    private val done = AtomicBoolean(false)
    private var eof = false

    override fun read(): Int = super.read().also { if (it < 0) eof = true }
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it < 0) eof = true }

    override fun close() {
        if (!done.compareAndSet(false, true)) return
        try {
            super.close()
        } finally {
            onClose(eof)
        }
    }
}

/** Output stream that runs [onClose] once; an exception from it reports a failed upload to the caller. */
open class CloseHookOutputStream(output: OutputStream, private val onClose: (failed: Boolean) -> Unit) : FilterOutputStream(output) {
    private val done = AtomicBoolean(false)
    private var failed = false

    override fun write(b: Int) = guard { out.write(b) }
    override fun write(b: ByteArray, off: Int, len: Int) = guard { out.write(b, off, len) }
    override fun flush() = guard { out.flush() }

    private inline fun guard(block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            failed = true
            throw e
        }
    }

    override fun close() {
        if (!done.compareAndSet(false, true)) return
        var error: Throwable? = null
        try {
            out.close()
        } catch (e: IOException) {
            failed = true
            error = e
        }
        try {
            onClose(failed)
        } catch (e: Throwable) {
            if (error == null) error = e else error.addSuppressed(e)
        }
        error?.let { throw it }
    }
}
