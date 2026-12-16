package probe.auth

import org.dexpace.sdk.core.auth.BearerToken
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import probe.client.Call
import probe.client.Sender
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CompletionStage

public interface Authenticator {
    public val scheme: String
    public val secretHeaders: Set<HttpHeaderName> get() = setOf(HttpHeaderName.AUTHORIZATION)
    public val secretQueryParameters: Set<String> get() = emptySet()

    @Throws(IOException::class)
    public fun authenticate(request: Request, call: Call, scopes: List<String>): Request

    public fun authenticateAsync(request: Request, call: Call, scopes: List<String>): CompletionStage<Request>? = null

    @Throws(IOException::class)
    public fun onChallenge(rejected: Request, response: Response, call: Call, scopes: List<String>): Request? = null
}

public class SecurityRequirement private constructor(
    public val alternatives: List<Map<String, List<String>>>,
) {
    public fun or(other: SecurityRequirement): SecurityRequirement = SecurityRequirement(alternatives + other.alternatives)
    public class Builder {
        private val alternatives = ArrayList<Map<String, List<String>>>()
        public fun alternative(schemes: Map<String, List<String>>): Builder = apply { alternatives += LinkedHashMap(schemes) }
        public fun build(): SecurityRequirement = SecurityRequirement(ArrayList(alternatives))
    }
    public companion object {
        @JvmField public val ANONYMOUS: SecurityRequirement = SecurityRequirement(listOf(emptyMap()))
        @JvmStatic public fun of(scheme: String, vararg scopes: String): SecurityRequirement =
            SecurityRequirement(listOf(mapOf(scheme to scopes.toList())))
        @JvmStatic public fun builder(): Builder = Builder()
    }
}

public class TokenRequest(public val scopes: List<String>)

/** Fetches tokens; the authenticator caches them. Takes the sender per fetch (never captured). */
public fun interface TokenCredential {
    @Throws(IOException::class)
    public fun getToken(request: TokenRequest, sender: Sender): BearerToken
    public fun getTokenAsync(request: TokenRequest, sender: Sender): CompletionStage<BearerToken>? = null
}

public class ApiKeyAuthenticator private constructor(override val scheme: String) : Authenticator {
    override fun authenticate(request: Request, call: Call, scopes: List<String>): Request = request
    public companion object {
        @JvmStatic public fun header(scheme: String, name: HttpHeaderName, key: String): ApiKeyAuthenticator = ApiKeyAuthenticator(scheme)
        @JvmStatic public fun query(scheme: String, name: String, key: String): ApiKeyAuthenticator = ApiKeyAuthenticator(scheme)
        @JvmStatic public fun cookie(scheme: String, name: String, key: String): ApiKeyAuthenticator = ApiKeyAuthenticator(scheme)
    }
}

public class HttpBasicAuthenticator(override val scheme: String, private val user: String, private val password: String) : Authenticator {
    override fun authenticate(request: Request, call: Call, scopes: List<String>): Request = request
    override fun toString(): String = "HttpBasicAuthenticator(scheme=$scheme, user=$user, password=***)"
}

public class HttpBearerAuthenticator @JvmOverloads constructor(
    override val scheme: String,
    private val credential: TokenCredential,
    private val refreshAhead: Duration = Duration.ofSeconds(30),
) : Authenticator {
    override fun authenticate(request: Request, call: Call, scopes: List<String>): Request = request
    override fun authenticateAsync(request: Request, call: Call, scopes: List<String>): CompletionStage<Request>? = null
    override fun onChallenge(rejected: Request, response: Response, call: Call, scopes: List<String>): Request? = null
}
