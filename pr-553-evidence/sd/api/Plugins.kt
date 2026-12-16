package probe.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.Tracer
import probe.auth.Authenticator
import probe.auth.SecurityRequirement
import probe.client.Call
import probe.events.EventDefinition
import probe.http.pipeline.HttpPipelineBuilder
import probe.http.pipeline.HttpPlugin
import probe.http.request.AttributeKey
import java.time.Duration

public class RetryContext internal constructor(
    public val request: Request,
    public val call: Call,
    public val attempt: Int,
    public val response: Response?,
    public val error: Throwable?,
    public val retryAfter: Duration?,
)

public fun interface RetryPredicate { public fun shouldRetry(context: RetryContext): Boolean }
public fun interface RetryDelay { public fun delay(context: RetryContext): Duration? }

public class Retry private constructor(builder: Builder) : HttpPlugin {
    override val id: String get() = ID
    override fun install(builder: HttpPipelineBuilder) {}
    public class Builder internal constructor() {
        public fun maxRetries(value: Int): Builder = this
        public fun baseDelay(value: Duration): Builder = this
        public fun maxDelay(value: Duration): Builder = this
        public fun maxWait(value: Duration): Builder = this
        public fun fixedDelay(value: Duration?): Builder = this
        public fun retryAfterHeaders(value: List<HttpHeaderName>): Builder = this
        public fun retryIf(value: RetryPredicate): Builder = this
        public fun delay(value: RetryDelay): Builder = this
        public fun idempotencyHeader(value: HttpHeaderName): Builder = this
        public fun attemptHeader(value: HttpHeaderName?): Builder = this
        public fun build(): Retry = Retry(this)
    }
    public companion object {
        public const val ID: String = "dexpace.retry"
        @JvmStatic public fun builder(): Builder = Builder()
        @JvmStatic public fun defaultRetryIf(): RetryPredicate = RetryPredicate { false }
        @JvmStatic public fun serverOverride(base: RetryPredicate): RetryPredicate = base
    }
}

public enum class HttpLogLevel { NONE, HEADERS, BODY_AND_HEADERS }

public class Logging private constructor() : HttpPlugin {
    override val id: String get() = ID
    override fun install(builder: HttpPipelineBuilder) {}
    public class Builder internal constructor() {
        public fun level(value: HttpLogLevel): Builder = this
        public fun allowedHeaderNames(value: Set<HttpHeaderName>): Builder = this
        public fun allowedQueryParamNames(value: Set<String>): Builder = this
        public fun redactedHeaderNamesLogged(value: Boolean): Builder = this
        public fun tracer(value: Tracer): Builder = this
        public fun bodyPreviewMaxBytes(value: Int): Builder = this
        public fun readAheadPreview(value: Boolean): Builder = this
        public fun build(): Logging = Logging()
    }
    public companion object {
        public const val ID: String = "dexpace.logging"
        @JvmField public val LEVEL: AttributeKey<HttpLogLevel> = AttributeKey.of("dexpace.logging.level", HttpLogLevel::class.java)
        @JvmStatic public fun builder(): Builder = Builder()
    }
}

public class Auth private constructor() : HttpPlugin {
    override val id: String get() = ID
    override fun install(builder: HttpPipelineBuilder) {}
    public class Builder internal constructor() {
        public fun authenticator(value: Authenticator): Builder = this
        public fun defaultSecurity(value: SecurityRequirement): Builder = this
        public fun build(): Auth = Auth()
    }
    public companion object {
        public const val ID: String = "dexpace.auth"
        @JvmStatic public fun builder(): Builder = Builder()
    }
}

public fun interface IdempotencyKeyGenerator { public fun newKey(): String }

public class Monitor private constructor() : HttpPlugin {
    override val id: String get() = ID
    override fun install(builder: HttpPipelineBuilder) {}
    public fun <T : Any> subscribe(definition: EventDefinition<T>, handler: EventHandler<T>): Subscription = Subscription { }
    public companion object {
        public const val ID: String = "dexpace.monitor"
        @JvmStatic public fun create(): Monitor = Monitor()
    }
}

public fun interface EventHandler<T : Any> { public fun handle(payload: T, callId: Long) }

/** AutoCloseable without a checked exception, so Java try-with-resources needs no catch. */
public fun interface Subscription : AutoCloseable { override fun close() }
