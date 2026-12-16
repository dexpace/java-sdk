package probe

import java.io.Closeable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.future.await
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

// A future completing with a Closeable (a delivered Response) races the awaiting coroutine's cancellation.
// Variant 1: kotlinx `await()`. Variant 2: suspendCancellableCoroutine whose resume closes a value the cancelled
// continuation drops (resume(value) { value.close() }).
class Value : Closeable { val closes = AtomicInteger(); override fun close() { closes.incrementAndGet() } }

fun spin(max: Int) { val n = ThreadLocalRandom.current().nextInt(max); var x = 0L; for (i in 0 until n) x += i; if (x == -1L) println() }

suspend fun awaitClosing(f: CompletableFuture<Value>): Value = suspendCancellableCoroutine { cont ->
    f.whenComplete { v, e -> if (e == null) cont.resume(v) { _, value, _ -> value.close() } else cont.resumeWith(Result.failure(e)) }
    cont.invokeOnCancellation { f.cancel(false) }
}

@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
fun main() {
    val rounds = 50_000
    for (variant in 1..2) {
        var delivered = 0; var closed = 0; var leaked = 0
        val barrier = CyclicBarrier(2)
        repeat(rounds) {
            val f = CompletableFuture<Value>()
            val v = Value()
            val got = AtomicReference<Value?>()
            val job = GlobalScope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                got.set(if (variant == 1) f.await() else awaitClosing(f))
            }
            val t = Thread { barrier.await(); spin(200); if (!f.complete(v)) v.close() }
            t.start()
            barrier.await(); spin(200)
            job.cancel()
            t.join()
            runBlocking { job.join() }
            if (got.get() != null) delivered++ else if (v.closes.get() > 0) closed++ else leaked++
        }
        println("java.version=" + System.getProperty("java.version") + " variant " + variant +
            (if (variant == 1) " await()" else " suspendCancellableCoroutine+resume(onCancellation)") +
            ": delivered=$delivered closed=$closed neither (leaked)=$leaked")
    }
}
