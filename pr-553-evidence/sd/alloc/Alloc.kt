package alloc

import java.lang.management.ManagementFactory
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

public class Req(public val n: Int)
public class Resp(public val n: Int)

public fun interface Transport { public fun execute(r: Req): Resp }

// Leaf: returns directly when the transport is blocking (no suspension, no dispatch).
internal suspend fun transportLeaf(t: Transport, r: Req): Resp =
    suspendCoroutineUninterceptedOrReturn { _ -> t.execute(r) }

internal suspend fun loggingSlot(t: Transport, r: Req): Resp { val x = transportLeaf(t, r); return x }
internal suspend fun retrySlot(t: Transport, r: Req): Resp {
    var attempt = 0
    while (true) { attempt++; val x = loggingSlot(t, r); if (x.n >= 0 || attempt > 3) return x }
}
internal suspend fun redirectSlot(t: Transport, r: Req): Resp {
    var hops = 0
    while (true) { val x = retrySlot(t, r); if (x.n != 302 || hops++ > 3) return x }
}
public class CallState(@JvmField public val t: Transport, @JvmField public val r: Req)
internal suspend fun CallState.runCall(): Resp { val x = redirectSlot(t, r); return x }

internal class Completion : Continuation<Any?> {
    override val context: CoroutineContext get() = EmptyCoroutineContext
    @JvmField var result: Any? = null
    override fun resumeWith(result: Result<Any?>) { this.result = result.getOrThrow() }
}

private val ENTRY: suspend CallState.() -> Resp = CallState::runCall

internal fun sendEngine(t: Transport, r: Req, c: Completion): Resp {
    @Suppress("UNCHECKED_CAST")
    val v = ENTRY.startCoroutineUninterceptedOrReturn(CallState(t, r), c)
    check(v !== COROUTINE_SUSPENDED)
    return v as Resp
}

// Plain blocking chain with the same shape, for comparison.
internal fun plainLogging(t: Transport, r: Req): Resp = t.execute(r)
internal fun plainRetry(t: Transport, r: Req): Resp { var a = 0; while (true) { a++; val x = plainLogging(t, r); if (x.n >= 0 || a > 3) return x } }
internal fun plainRedirect(t: Transport, r: Req): Resp { var h = 0; while (true) { val x = plainRetry(t, r); if (x.n != 302 || h++ > 3) return x } }

public fun main(args: Array<String>) {
    val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    val tid = Thread.currentThread().id
    val t = Transport { r -> Resp(r.n) }
    val req = Req(200)
    val n = 2_000_000
    var sink = 0L
    fun measure(name: String, body: () -> Resp) {
        repeat(5) { repeat(n) { sink += body().n } }        // warm up (JIT)
        val b0 = mx.getThreadAllocatedBytes(tid)
        repeat(n) { sink += body().n }
        val b1 = mx.getThreadAllocatedBytes(tid)
        println("$name: ${"%.1f".format((b1 - b0).toDouble() / n)} B/call")
    }
    measure("bare transport") { t.execute(req) }
    measure("plain blocking chain") { plainRedirect(t, req) }
    measure("suspend chain, new completion per call") { sendEngine(t, req, Completion()) }
    val shared = Completion()
    measure("suspend chain, shared completion") { sendEngine(t, req, shared) }
    println("java.version=${System.getProperty("java.version")} sink=$sink")
}
