package org.graphiks.dawn4k.webgpu.toolkit

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.*
import org.graphiks.dawn4k.webgpu.toolkit.internal.currentOsThreadId

/**
 * A dispatcher pinned to one OS thread. Borrowed dispatchers must provide that guarantee.
 *
 * Under `Manual` progression the toolkit pumps on the owner only while a Dawn operation is
 * in flight, and leaves the thread to the application's single driver otherwise.
 */
class DawnExecutionOwner private constructor(
    internal val dispatcher: CoroutineDispatcher,
    private val resource: AutoCloseable?,
) : AutoCloseable {
    private val thread = atomic(0L)
    private val closed = atomic(false)
    private val progressing = atomic(false)

    /**
     * Whether this owner owns its thread: a dedicated owner releases it on [close], while a
     * borrowed one only pins the caller's dispatcher and stays the caller's to close.
     */
    internal val isDedicated: Boolean get() = resource != null

    companion object {
        @OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
        fun dedicated(name: String = "dawn4k-toolkit"): DawnExecutionOwner {
            val dispatcher = newSingleThreadContext(name)
            return DawnExecutionOwner(dispatcher, dispatcher)
        }
        /** limitedParallelism(1) alone does not pin work to one OS thread. */
        fun borrow(dispatcher: CoroutineDispatcher): DawnExecutionOwner = DawnExecutionOwner(dispatcher, null)
    }

    internal fun checkThread() {
        check(!closed.value) { "execution owner is closed" }
        val current = currentOsThreadId().toLong()
        thread.compareAndSet(0L, current)
        check(thread.value == current) { "execution owner changed OS thread; use a pinned dispatcher" }
    }

    /** Whether the calling thread is the pinned one; a probe never steals the pin. */
    internal fun isOnOwnerThread(): Boolean {
        val pinned = thread.value
        return pinned != 0L && pinned == currentOsThreadId().toLong()
    }

    internal fun requireOutsideProgress() {
        check(!progressing.value || thread.value != currentOsThreadId().toLong()) {
            "session operations cannot reenter event progression; enqueue deferred work instead"
        }
    }

    internal fun processEvents(process: () -> Unit) {
        checkThread()
        check(progressing.compareAndSet(false, true)) { "event progression cannot reenter itself" }
        try { process() } finally { progressing.value = false }
    }

    suspend fun <T> run(block: suspend CoroutineScope.() -> T): T {
        // A closed owner's thread is gone: dispatching to it would park the caller forever.
        check(!closed.value) { "execution owner is closed" }
        return withContext(dispatcher) {
            checkThread()
            try { coroutineScope(block) } finally { checkThread() }
        }
    }

    /**
     * Runs [block] on the owner's thread and returns its result, for a caller that is not a
     * coroutine — opening a context, for instance.
     */
    fun <T> runBlocking(block: suspend CoroutineScope.() -> T): T = kotlinx.coroutines.runBlocking(dispatcher) {
        checkThread()
        try { coroutineScope(block) } finally { checkThread() }
    }

    /**
     * Retires this owner for good: a later [run], [runBlocking] or [checkThread] fails fast
     * with `execution owner is closed`. The toolkit calls it only for a dedicated owner,
     * together with its instance; a borrowed dispatcher is never closed by the toolkit, and
     * the owner stays usable for the next instance opened on it — a retried startup, a
     * reopened window. Closing a borrowed owner is the caller's decision, and fences it the
     * same way.
     */
    override fun close() {
        if (closed.compareAndSet(false, true)) resource?.close()
    }
}
