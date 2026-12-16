package probe.http.request

import probe.auth.SecurityRequirement
import java.time.Duration
import java.util.Objects

public class AttributeKey<T : Any> private constructor(public val name: String, public val type: Class<T>) {
    override fun toString(): String = "AttributeKey($name)"
    public companion object {
        @JvmStatic
        public fun <T : Any> of(name: String, type: Class<T>): AttributeKey<T> = AttributeKey(name, type)
    }
}

public class RequestOptions private constructor(
    public val timeout: Duration?,
    public val attemptTimeout: Duration?,
    public val maxRetries: Int?,
    public val security: SecurityRequirement?,
    public val operationName: String?,
    private val attributes: Map<AttributeKey<*>, Any>,
) {
    public fun <T : Any> attribute(key: AttributeKey<T>): T? = key.type.cast(attributes[key])
    public fun newBuilder(): Builder = Builder(this)
    override fun equals(other: Any?): Boolean = other is RequestOptions && timeout == other.timeout
    override fun hashCode(): Int = Objects.hash(timeout, attemptTimeout, maxRetries, security, operationName, attributes)

    public class Builder {
        private var timeout: Duration? = null
        private var attemptTimeout: Duration? = null
        private var maxRetries: Int? = null
        private var security: SecurityRequirement? = null
        private var operationName: String? = null
        private val attributes: LinkedHashMap<AttributeKey<*>, Any> = LinkedHashMap()
        public constructor()
        public constructor(options: RequestOptions) { timeout = options.timeout }
        public fun timeout(value: Duration?): Builder = apply { timeout = value }
        public fun attemptTimeout(value: Duration?): Builder = apply { attemptTimeout = value }
        public fun maxRetries(value: Int?): Builder = apply { maxRetries = value }
        public fun security(value: SecurityRequirement?): Builder = apply { security = value }
        public fun operationName(value: String?): Builder = apply { operationName = value }
        public fun <T : Any> attribute(key: AttributeKey<T>, value: T?): Builder = apply {
            if (value == null) attributes.remove(key) else attributes[key] = value
        }
        public fun build(): RequestOptions =
            RequestOptions(timeout, attemptTimeout, maxRetries, security, operationName, LinkedHashMap(attributes))
    }

    public companion object {
        @JvmStatic public fun builder(): Builder = Builder()
        @JvmField public val EMPTY: RequestOptions = Builder().build()
    }
}
