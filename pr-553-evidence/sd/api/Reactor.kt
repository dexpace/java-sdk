@file:JvmName("ReactorAdapters")
package probe.async.reactor

import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.sse.ServerSentEvent
import probe.client.Sender
import probe.http.request.RequestOptions
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.scheduler.Scheduler
import reactor.core.scheduler.Schedulers
import java.util.concurrent.Executor

@JvmOverloads
public fun Sender.sendMono(request: Request, options: RequestOptions = RequestOptions.EMPTY, executor: Executor? = null): Mono<Response> =
    Mono.fromFuture { sendAsync(request, options, executor ?: executor() ?: Schedulers.boundedElastic().let { s -> Executor { s.schedule(it) } }) }

@JvmOverloads
public fun Sender.events(request: Request, options: RequestOptions = RequestOptions.EMPTY, scheduler: Scheduler = Schedulers.boundedElastic()): Flux<ServerSentEvent> =
    Flux.empty<ServerSentEvent>().subscribeOn(scheduler)
