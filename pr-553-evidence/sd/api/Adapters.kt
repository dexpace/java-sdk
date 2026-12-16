@file:JvmName("Coroutines")
package probe.async.coroutines

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.sse.ServerSentEvent
import probe.client.Sender
import probe.http.request.RequestOptions
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Awaits sendAsync; cancelling the coroutine aborts the call; a late response is closed. */
public suspend fun Sender.sendAwait(
    request: Request,
    options: RequestOptions = RequestOptions.EMPTY,
    executor: Executor = executor() ?: Dispatchers.IO.asExecutor(),
): Response {
    val future = sendAsync(request, options, executor)
    return suspendCancellableCoroutine { cont ->
        future.whenComplete { r, e ->
            if (e != null) cont.resumeWithException(e) else cont.resume(r) { _, late, _ -> late.close() }
        }
        cont.invokeOnCancellation { future.cancel(false) }
    }
}

public fun Sender.events(request: Request, options: RequestOptions = RequestOptions.EMPTY): Flow<ServerSentEvent> =
    flow { val r = sendAwait(request, options); r.close() }

/** Shadowing check: the member send(request, options) must not shadow this name. */
public suspend fun caller(s: Sender, r: Request): Response = s.sendAwait(r)
