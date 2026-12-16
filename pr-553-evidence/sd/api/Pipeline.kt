package probe.http.pipeline

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.util.Clock
import probe.client.Call
import probe.client.HttpClient
import probe.client.Sender
import probe.events.EventSink
import probe.http.request.AttributeKey
import probe.http.request.RequestOptions
import probe.instrumentation.ContextPropagator
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService

public enum class Position { CALL, ATTEMPT }

public class Order private constructor(
    private val beforeIds: Set<String>,
    private val afterIds: Set<String>,
) {
    public fun andBefore(vararg pluginIds: String): Order = Order(beforeIds + pluginIds, afterIds)
    public fun andAfter(vararg pluginIds: String): Order = Order(beforeIds, afterIds + pluginIds)
    override fun toString(): String = "Order(before=$beforeIds, after=$afterIds)"
    public companion object {
        @JvmField public val NONE: Order = Order(emptySet(), emptySet())
        @JvmStatic public fun before(vararg pluginIds: String): Order = Order(pluginIds.toSet(), emptySet())
        @JvmStatic public fun after(vararg pluginIds: String): Order = Order(emptySet(), pluginIds.toSet())
    }
}

public fun interface RequestHook {
    @Throws(IOException::class)
    public fun onRequest(request: Request, call: Call): Request
}

public fun interface ResponseHook {
    @Throws(IOException::class)
    public fun onResponse(response: Response, call: Call): Response
}

public fun interface FailureHook {
    public fun onFailure(error: IOException, call: Call): IOException
}

public fun interface Interceptor {
    @Throws(IOException::class)
    public fun intercept(request: Request, chain: Chain): Response
}

public class Chain internal constructor(public val call: Call) {
    @Throws(IOException::class)
    public fun proceed(request: Request): Response = TODO()
    public fun <T : Any> with(key: AttributeKey<T>, value: T): Chain = this
    public fun <T : Any> attribute(key: AttributeKey<T>): T? = call.options.attribute(key)
}

public interface HttpPlugin {
    public val id: String
    public val version: String? get() = null
    public val requires: Set<String> get() = emptySet()
    public val requiresSdk: String? get() = null
    public fun install(builder: HttpPipelineBuilder)
}

public class HttpPipeline private constructor(private val transport: HttpClient) : Sender {
    @Throws(IOException::class)
    override fun send(request: Request, options: RequestOptions): Response = transport.execute(request, Call.NONE)
    override fun sendAsync(request: Request, options: RequestOptions, executor: Executor): CompletableFuture<Response> = TODO()
    override fun executor(): Executor? = null
    public fun newBuilder(): HttpPipelineBuilder = HttpPipelineBuilder(transport)
    public fun asTransport(): HttpClient = HttpClient { r, c -> transport.execute(r, c) }
    public fun describe(): String = ""
    public companion object {
        @JvmStatic public fun builder(transport: HttpClient): HttpPipelineBuilder = HttpPipelineBuilder(transport)
        internal fun create(transport: HttpClient): HttpPipeline = HttpPipeline(transport)
    }
}

public class HttpPipelineBuilder internal constructor(private val transport: HttpClient) {
    public fun install(plugin: HttpPlugin): HttpPipelineBuilder = this
    public fun remove(pluginId: String): HttpPipelineBuilder = this

    @JvmOverloads
    public fun onRequest(position: Position, order: Order = Order.NONE, hook: RequestHook): HttpPipelineBuilder = this
    @JvmOverloads
    public fun onResponse(position: Position, order: Order = Order.NONE, hook: ResponseHook): HttpPipelineBuilder = this
    @JvmOverloads
    public fun onFailure(position: Position, order: Order = Order.NONE, hook: FailureHook): HttpPipelineBuilder = this
    @JvmOverloads
    public fun intercept(position: Position, order: Order = Order.NONE, interceptor: Interceptor): HttpPipelineBuilder = this

    public fun defaults(options: RequestOptions): HttpPipelineBuilder = this
    public fun executor(executor: Executor): HttpPipelineBuilder = this
    public fun scheduler(scheduler: ScheduledExecutorService): HttpPipelineBuilder = this
    public fun clock(clock: Clock): HttpPipelineBuilder = this
    public fun propagate(propagator: ContextPropagator): HttpPipelineBuilder = this
    public fun trustOrigin(origin: String): HttpPipelineBuilder = this
    public fun secretHeader(name: HttpHeaderName): HttpPipelineBuilder = this
    public fun secretQueryParameter(name: String): HttpPipelineBuilder = this
    public fun eventSink(sink: EventSink): HttpPipelineBuilder = this
    public fun build(): HttpPipeline = HttpPipeline.create(transport)

    /** Slot configuration: unreachable from Java source and from other modules. */
    @JvmSynthetic
    internal fun configureRetrySlot(config: Any) {}
}
