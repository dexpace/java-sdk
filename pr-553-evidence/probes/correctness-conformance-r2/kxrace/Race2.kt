import kotlinx.coroutines.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.CompletionException
import java.util.concurrent.atomic.*

class Res2 { val closed = AtomicInteger(0); fun close() { closed.incrementAndGet() } }

suspend fun CompletableFuture<Res2>.awaitClosing(): Res2 = suspendCancellableCoroutine { cont ->
    whenComplete { v, e ->
        if (e == null) cont.resume(v) { _, value, _ -> value.close() }
        else cont.resumeWith(Result.failure((e as? CompletionException)?.cause ?: e))
    }
    cont.invokeOnCancellation { cancel(false) }
}

fun main() {
    val pool = Executors.newFixedThreadPool(2)
    val disp = pool.asCoroutineDispatcher()
    var leaked = 0; var delivered = 0; var closed = 0; var doubleClosed = 0
    val runs = 20000
    repeat(runs) {
        val f = CompletableFuture<Res2>()
        val res = Res2()
        val got = AtomicReference<Res2?>(null)
        val started = CountDownLatch(1)
        val job = CoroutineScope(disp).launch {
            started.countDown()
            try { got.set(f.awaitClosing()) } catch (e: kotlinx.coroutines.CancellationException) { }
        }
        started.await()
        val barrier = CyclicBarrier(2)
        val t = Thread { barrier.await(); f.complete(res) }
        t.start()
        barrier.await(); job.cancel()
        t.join(); runBlocking { job.join() }
        val engineCloses = !(f.isDone && !f.isCancelled && f.getNow(null) === res)
        if (engineCloses) res.close()
        when {
            got.get() != null && res.closed.get() == 0 -> delivered++
            got.get() == null && res.closed.get() == 1 -> closed++
            got.get() == null && res.closed.get() == 0 -> leaked++
            else -> doubleClosed++
        }
    }
    println("runs=$runs delivered=$delivered closedOnce=$closed leaked=$leaked other=$doubleClosed")
    pool.shutdown()
}
