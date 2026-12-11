package dev.strata.files.net

import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import dev.strata.files.vfs.bestEffort

/**
 * Keeps open connections per location so browsing does not log in for every listing.
 * A connection is leased to one caller at a time ([acquire] / [release]); idle ones are closed after
 * [idleTimeoutMs]. There is no upper limit on leases: a copy from a server to itself needs two at once.
 */
class ConnectionPool<C : Any>(
    private val idleTimeoutMs: Long = 60_000,
    private val maxIdlePerKey: Int = 2,
    /** A connection idle at least this long is checked with [isAlive] before reuse. */
    private val validateAfterMs: Long = 5_000,
    private val isAlive: (C) -> Boolean = { true },
    private val closeConnection: (C) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    sweep: Boolean = true,
) : Closeable {
    private class Idle<C>(val conn: C, val since: Long)

    private val idle = HashMap<String, ArrayDeque<Idle<C>>>()
    /** Bumped by [evict] so leases taken before it are closed instead of returned. */
    private val generation = HashMap<String, Int>()
    private val leased = HashMap<C, Pair<String, Int>>()
    private var closed = false
    private val sweeper: ScheduledFuture<*>? =
        if (sweep) SWEEPER.scheduleWithFixedDelay({ evictIdle() }, idleTimeoutMs / 2, idleTimeoutMs / 2, TimeUnit.MILLISECONDS) else null

    fun acquire(key: String, open: () -> C): C {
        while (true) {
            val candidate = synchronized(this) {
                check(!closed) { "pool closed" }
                idle[key]?.removeLastOrNull()
            } ?: break
            val stale = clock() - candidate.since >= validateAfterMs
            if (!stale || runCatching { isAlive(candidate.conn) }.getOrDefault(false)) {
                return lease(key, candidate.conn)
            }
            quietClose(candidate.conn)
        }
        return lease(key, open())
    }

    private fun lease(key: String, conn: C): C {
        synchronized(this) { leased[conn] = key to (generation[key] ?: 0) }
        return conn
    }

    /** Returns [conn]; when [reusable] is false (broken or in an unknown state) it is closed instead. */
    fun release(conn: C, reusable: Boolean) {
        val toClose = synchronized(this) {
            val (key, gen) = leased.remove(conn) ?: return
            val queue = idle.getOrPut(key) { ArrayDeque() }
            if (!reusable || closed || gen != (generation[key] ?: 0) || queue.size >= maxIdlePerKey) {
                conn
            } else {
                queue.addLast(Idle(conn, clock()))
                null
            }
        }
        toClose?.let(::quietClose)
    }

    /**
     * Runs [block] on a leased connection. A failure for which [isBroken] is true closes the connection;
     * others (file not found, permission denied) return it to the pool.
     */
    inline fun <R> use(key: String, noinline open: () -> C, isBroken: (Throwable) -> Boolean, block: (C) -> R): R {
        val conn = acquire(key, open)
        var reusable = true
        try {
            return block(conn)
        } catch (t: Throwable) {
            if (isBroken(t)) reusable = false
            throw t
        } finally {
            release(conn, reusable)
        }
    }

    /** Closes idle connections for [key] now; leased ones are closed when returned (settings changed). */
    fun evict(key: String) {
        val drop = synchronized(this) {
            generation[key] = (generation[key] ?: 0) + 1
            idle.remove(key)?.map { it.conn }.orEmpty()
        }
        drop.forEach(::quietClose)
    }

    fun evictIdle() {
        val now = clock()
        val drop = mutableListOf<C>()
        synchronized(this) {
            for (queue in idle.values) {
                val it = queue.iterator()
                while (it.hasNext()) {
                    val i = it.next()
                    if (now - i.since >= idleTimeoutMs) {
                        drop += i.conn
                        it.remove()
                    }
                }
            }
        }
        drop.forEach(::quietClose)
    }

    fun idleCount(key: String): Int = synchronized(this) { idle[key]?.size ?: 0 }

    override fun close() {
        sweeper?.cancel(false)
        val drop = synchronized(this) {
            closed = true
            idle.values.flatMap { q -> q.map { it.conn } }.also { idle.clear() }
        }
        drop.forEach(::quietClose)
    }

    private fun quietClose(conn: C) {
        bestEffort { closeConnection(conn) }
    }

    private companion object {
        val SWEEPER = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "strata-net-idle").apply { isDaemon = true }
        }
    }
}
