// Compile-check of the public API shapes in the system design. Packages are prefixed with
// "probe." so they do not clash with the same-named classes in the a204323 sdk-core jar.
package probe.client

import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseHandler
import probe.events.EventDefinition
import probe.http.request.RequestOptions
import probe.instrumentation.CapturedContext
import java.io.IOException
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor
import java.util.concurrent.Future

/** Transport SPI v2. */
public fun interface HttpClient : AutoCloseable {
    @Throws(IOException::class)
    public fun execute(request: Request, call: Call): Response

    @Throws(IOException::class)
    public fun execute(request: Request): Response = execute(request, Call.NONE)

    /** Non-null only when the transport never blocks the calling thread on this path. */
    public fun executeAsync(request: Request, call: Call): CompletionStage<Response>? = null

    override fun close() {}
}

/** What callers, paginators and adapters send through. */
public fun interface Sender {
    @Throws(IOException::class)
    public fun send(request: Request, options: RequestOptions): Response

    @Throws(IOException::class)
    public fun send(request: Request): Response = send(request, RequestOptions.EMPTY)

    public fun sendAsync(request: Request, options: RequestOptions, executor: Executor): CompletableFuture<Response> {
        val f = CompletableFuture<Response>()
        executor.execute {
            try { f.complete(send(request, options)) } catch (t: Throwable) { f.completeExceptionally(t) }
        }
        return f
    }

    public fun sendAsync(request: Request, options: RequestOptions): CompletableFuture<Response> =
        sendAsync(request, options, executor() ?: throw IllegalStateException("no executor"))

    public fun sendAsync(request: Request): CompletableFuture<Response> = sendAsync(request, RequestOptions.EMPTY)

    public fun <T> sendAsync(request: Request, handler: ResponseHandler<T>, options: RequestOptions, executor: Executor): CompletableFuture<T> =
        sendAsync(request, options, executor).thenApply { r -> r.use { handler.handle(it) } }

    public fun <T> sendAsync(request: Request, handler: ResponseHandler<T>, options: RequestOptions): CompletableFuture<T> =
        sendAsync(request, handler, options, executor() ?: throw IllegalStateException("no executor"))

    public fun <T> sendAsync(request: Request, handler: ResponseHandler<T>): CompletableFuture<T> =
        sendAsync(request, handler, RequestOptions.EMPTY)

    /** The executor `sendAsync` uses when none is passed; null when the sender has none. */
    public fun executor(): Executor? = null

    public companion object {
        @JvmStatic
        public fun of(transport: HttpClient): Sender = Sender { r, _ -> transport.execute(r) }
    }
}

/** `awaitUntil` callback: returns true when the awaited condition holds; called with the time left. */
public fun interface TimedWait {
    @Throws(InterruptedException::class)
    public fun tryWait(remaining: Duration): Boolean
}

/** The per-call object. Final; only the SDK creates it. */
public class Call internal constructor(
    public val id: Long,
    public val options: RequestOptions,
) {
    public val attempt: Int get() = 1
    public val hop: Int get() = 0
    public val isCancelled: Boolean get() = false
    public val context: CapturedContext get() = TODO()
    public val sideSender: Sender get() = TODO()

    public fun remaining(): Duration? = null

    @Throws(IOException::class)
    public fun sleep(duration: Duration) { TODO() }

    @Throws(IOException::class)
    public fun <T> await(future: Future<T>): T = TODO()

    @Throws(IOException::class)
    public fun awaitUntil(wait: TimedWait) { TODO() }

    public fun <T> fork(task: Callable<T>): CompletableFuture<T> = TODO()

    @Throws(IOException::class)
    public fun send(request: Request): Response = TODO()

    public fun isObserved(event: EventDefinition<*>): Boolean = false

    public fun <T : Any> emit(event: EventDefinition<T>, payload: T) {}

    public fun onAbort(hook: Runnable) {}

    public companion object {
        @JvmField
        public val NONE: Call = Call(0L, RequestOptions.EMPTY)
    }
}

/** Shared failure classification both transports (and third-party ones) call. */
public object TransportFailures {
    /** Throws DeadlineExceededException / InterruptedIOException when the call may not send. */
    @JvmStatic
    @Throws(IOException::class)
    public fun checkBeforeSend(call: Call) {}

    /** Maps a native failure to the canonical one, reading the call's flags first. */
    @JvmStatic
    public fun classify(error: IOException, call: Call): IOException = error

    /** Restores the interrupt flag and returns the InterruptedIOException to throw. */
    @JvmStatic
    public fun interrupted(error: InterruptedException, call: Call): java.io.InterruptedIOException =
        java.io.InterruptedIOException("interrupted").also { it.initCause(error); Thread.currentThread().interrupt() }
}
