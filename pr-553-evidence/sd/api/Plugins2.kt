package probe.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import probe.client.Call
import probe.http.pipeline.HttpPipelineBuilder
import probe.http.pipeline.HttpPlugin
import java.net.URL

public class RedirectContext internal constructor(
    public val request: Request,
    public val response: Response,
    public val location: URL,
    public val hop: Int,
    public val crossOrigin: Boolean,
    public val call: Call,
)

public fun interface RedirectPredicate { public fun shouldRedirect(context: RedirectContext): Boolean }

public class Redirect private constructor() : HttpPlugin {
    override val id: String get() = ID
    override fun install(builder: HttpPipelineBuilder) {}
    public class Builder internal constructor() {
        public fun maxHops(value: Int): Builder = this
        public fun allowedMethods(value: Set<Method>): Builder = this
        public fun locationHeader(value: HttpHeaderName): Builder = this
        public fun follow303(value: Boolean): Builder = this
        public fun allowSchemeDowngrade(value: Boolean): Builder = this
        public fun shouldRedirect(value: RedirectPredicate?): Builder = this
        public fun build(): Redirect = Redirect()
    }
    public companion object {
        public const val ID: String = "dexpace.redirect"
        @JvmStatic public fun builder(): Builder = Builder()
    }
}

public class Idempotency private constructor() : HttpPlugin {
    override val id: String get() = ID
    override fun install(builder: HttpPipelineBuilder) {}
    public class Builder internal constructor() {
        public fun header(value: HttpHeaderName): Builder = this
        public fun methods(value: Set<Method>): Builder = this
        public fun keyGenerator(value: IdempotencyKeyGenerator): Builder = this
        public fun respectExisting(value: Boolean): Builder = this
        public fun build(): Idempotency = Idempotency()
    }
    public companion object {
        public const val ID: String = "dexpace.idempotency"
        @JvmStatic public fun builder(): Builder = Builder()
    }
}

public class UserAgent private constructor() : HttpPlugin {
    override val id: String get() = ID
    override fun install(builder: HttpPipelineBuilder) {}
    public enum class Mode { APPEND, REPLACE }
    public class Builder internal constructor() {
        public fun addToken(token: String): Builder = this
        public fun headerName(value: HttpHeaderName): Builder = this
        public fun mode(value: Mode): Builder = this
        public fun build(): UserAgent = UserAgent()
    }
    public companion object {
        public const val ID: String = "dexpace.user-agent"
        @JvmStatic public fun builder(): Builder = Builder()
    }
}

public class SetDate private constructor() : HttpPlugin {
    override val id: String get() = ID
    override fun install(builder: HttpPipelineBuilder) {}
    public companion object {
        public const val ID: String = "dexpace.set-date"
        @JvmStatic public fun create(): SetDate = SetDate()
    }
}

public class ThrowOnHttpError private constructor() : HttpPlugin {
    override val id: String get() = ID
    override fun install(builder: HttpPipelineBuilder) {}
    public companion object {
        public const val ID: String = "dexpace.throw-on-http-error"
        @JvmStatic public fun create(): ThrowOnHttpError = ThrowOnHttpError()
    }
}
