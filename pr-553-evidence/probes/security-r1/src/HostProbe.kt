import okhttp3.HttpUrl.Companion.toHttpUrl
import org.dexpace.sdk.core.auth.KeyCredential
import org.dexpace.sdk.core.client.HttpClient
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipelineBuilder
import org.dexpace.sdk.core.http.pipeline.steps.DefaultRedirectStep
import org.dexpace.sdk.core.http.pipeline.steps.KeyCredentialAuthStep
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import java.net.URI
import java.net.URL
import java.util.Locale

fun main() {
    val trusted = "ibm.example"
    for (h in listOf("ıbm.example", "İbm.example", "Key.example", "straße.example", "API.EXAMPLE.com", "ibm.example.")) {
        val ignoreCase = h.equals(if (h.startsWith("K")) "key.example" else if (h.startsWith("stra")) "strasse.example" else trusted, ignoreCase = true)
        val lowerRoot = h.lowercase()
        val okHost = try { "https://$h/".toHttpUrl().host } catch (e: Exception) { "reject: ${e.javaClass.simpleName}" }
        val urlHost = try { URL("https://$h/").host } catch (e: Exception) { "reject: ${e.javaClass.simpleName}" }
        val uriHost = try { URI("https://$h/").host } catch (e: Exception) { "reject: ${e.javaClass.simpleName}" }
        val idn = try { java.net.IDN.toASCII(h) } catch (e: Exception) { "reject" }
        println("host=${h.map { if (it.code > 127) "U+%04X".format(it.code) else it.toString() }.joinToString("")} equalsIgnoreCase(ascii)=$ignoreCase lowercase()=$lowerRoot okhttp=$okHost url=$urlHost uri=$uriHost IDN.toASCII=$idn")
    }
    // Today's pipeline: redirect from https://ibm.example to https://ıbm.example with an X-Api-Key credential.
    val sent = mutableListOf<Request>()
    val transport = HttpClient { req ->
        sent += req
        val b = Response.builder().request(req).protocol(Protocol.HTTP_1_1)
        if (sent.size == 1) b.status(Status.fromCode(302)).headers(org.dexpace.sdk.core.http.common.Headers.builder().addUnsafeNonAscii("Location", "https://ıbm.example/next").build()) else b.status(Status.fromCode(200))
        b.build()
    }
    val pipeline = HttpPipelineBuilder(transport)
        .append(DefaultRedirectStep())
        .append(KeyCredentialAuthStep(KeyCredential("secret", HttpHeaderName.fromString("X-Api-Key"))))
        .build()
    pipeline.execute(Request.builder().url("https://ibm.example/start").get().build()).close()
    sent.forEachIndexed { i, r -> println("request ${i + 1}: host=${r.url.host.map { if (it.code > 127) "U+%04X".format(it.code) else it.toString() }.joinToString("")} X-Api-Key=${r.headers.get("X-Api-Key")}") }
}
