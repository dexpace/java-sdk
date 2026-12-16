@file:JvmName("NettyAdapters")
package probe.async.netty

import io.netty.util.concurrent.EventExecutor
import io.netty.util.concurrent.Future
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import probe.client.Sender
import probe.http.request.RequestOptions
import java.util.concurrent.Executor

/** The promise completes on [promiseExecutor]; the engine runs on [executor], never on the event loop. */
@JvmOverloads
public fun Sender.sendNetty(
    request: Request,
    promiseExecutor: EventExecutor,
    options: RequestOptions = RequestOptions.EMPTY,
    executor: Executor? = null,
): Future<Response> {
    val promise = promiseExecutor.newPromise<Response>()
    val f = sendAsync(request, options, executor ?: executor() ?: throw IllegalStateException("no executor"))
    f.whenComplete { r, e -> if (e != null) promise.tryFailure(e) else if (!promise.trySuccess(r)) r.close() }
    promise.addListener { if (it.isCancelled) f.cancel(true) }
    return promise
}
