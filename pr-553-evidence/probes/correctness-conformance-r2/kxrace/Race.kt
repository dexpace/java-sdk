import kotlinx.coroutines.*
import kotlinx.coroutines.future.await
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.atomic.*

class Res { val closed = AtomicBoolean(false); fun close() { closed.set(true) } }

fun main() {
    val pool = Executors.newFixedThreadPool(2)
    val disp = pool.asCoroutineDispatcher()
    var leaked = 0; var delivered = 0; var closedCount = 0; var cancelledNoValue = 0
    val runs = 20000
    repeat(runs) {
        val f = CompletableFuture<Res>()
        val res = Res()
        val got = AtomicReference<Res?>(null)
        val started = CountDownLatch(1)
        val job = CoroutineScope(disp).launch {
            started.countDown()
            try { got.set(f.await()) } catch (e: CancellationException) { }
        }
        started.await()
        Thread.sleep(0)
        val barrier = CyclicBarrier(2)
        val t = Thread { barrier.await(); f.complete(res) }
        t.start()
        barrier.await(); job.cancel()
        t.join(); runBlocking { job.join() }
        // engine side: its complete won (f.isDone with res and not cancelled) so engine closes nothing
        val engineCloses = !(f.isDone && !f.isCancelled && f.getNow(null) === res)
        if (engineCloses) res.close()
        when {
            got.get() != null -> delivered++
            res.closed.get() -> closedCount++
            else -> leaked++
        }
    }
    println("runs=$runs delivered=$delivered closedByEngine=$closedCount leaked=$leaked")
    pool.shutdown()
}
