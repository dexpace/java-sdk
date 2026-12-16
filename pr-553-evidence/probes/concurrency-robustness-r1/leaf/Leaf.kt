package probe

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.createCoroutineUnintercepted
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.coroutines.resume

internal val log = StringBuilder()

/** A leaf that checks for completion, then registers, then arms its deadline timer. The stage completes
 *  in the window between the check and the registration (as another thread may complete it). */
internal suspend fun naiveLeaf(stage: CompletableFuture<String>, driver: Executor): String =
    suspendCoroutineUninterceptedOrReturn { cont: Continuation<String> ->
        if (stage.isDone) return@suspendCoroutineUninterceptedOrReturn stage.join()
        stage.complete("headers") // the window: completed by "another thread" right here
        stage.whenComplete { v, _ -> driver.execute { cont.resume(v) } }
        log.append("leaf: arming the deadline timer; ")
        COROUTINE_SUSPENDED
    }

internal suspend fun body(stage: CompletableFuture<String>, driver: Executor): String {
    val r = naiveLeaf(stage, driver)
    log.append("engine: continued past the leaf with '$r' (call may complete here); ")
    return r
}

public fun main() {
    val direct = Executor { it.run() } // AsyncDriver on a direct executor, as the `async` gate scenario uses
    val done = object : Continuation<String> {
        override val context = EmptyCoroutineContext
        override fun resumeWith(result: Result<String>) { log.append("call completed: $result; ") }
    }
    val c = (suspend { body(CompletableFuture<String>(), direct) }).createCoroutineUnintercepted(done)
    c.resume(Unit)
    println(log)
}
