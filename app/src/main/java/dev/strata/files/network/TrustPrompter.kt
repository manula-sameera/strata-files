package dev.strata.files.network

import dev.strata.files.net.TrustPrompt
import dev.strata.files.net.TrustRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Bridges a backend's trust question (asked on an IO thread) to a dialog in the UI.
 * One question at a time; no answer within two minutes counts as "don't trust".
 */
class TrustPrompter : TrustPrompt {
    class Pending(val request: TrustRequest, internal val answer: CompletableDeferred<Boolean>)

    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending.asStateFlow()
    private val lock = ReentrantLock()

    override fun confirm(request: TrustRequest): Boolean = lock.withLock {
        val p = Pending(request, CompletableDeferred())
        _pending.value = p
        try {
            runBlocking { withTimeoutOrNull(120_000) { p.answer.await() } } ?: false
        } finally {
            _pending.compareAndSet(p, null)
        }
    }

    fun answer(trust: Boolean) {
        _pending.value?.answer?.complete(trust)
    }
}
