package snip
import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.http.common.HttpHeaderName
internal fun fixed(scheme: String, key: String): ApiKeyAuthenticator =
    ApiKeyAuthenticator.header(scheme, HttpHeaderName.AUTHORIZATION, "SharedAccessKey $key")
