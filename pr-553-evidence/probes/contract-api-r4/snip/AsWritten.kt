package snip
import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
internal fun asWritten(scheme: String, key: String): ApiKeyAuthenticator =
    ApiKeyAuthenticator.header(scheme, "Authorization", "SharedAccessKey $key")
