import org.dexpace.sdk.core.client.HttpClient
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipelineBuilder
import org.dexpace.sdk.core.http.pipeline.steps.DefaultRetryStep
import org.dexpace.sdk.core.http.pipeline.steps.HttpRetryOptions
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import java.time.Duration

fun main() {
    val cases = listOf<Pair<String, HttpRetryOptions.Builder.() -> Unit>>(
        "fixedDelay(-5ms)" to { fixedDelay(Duration.ofMillis(-5)) },
        "baseDelay(-5ms)" to { baseDelay(Duration.ofMillis(-5)) },
        "maxDelay(-5ms)" to { maxDelay(Duration.ofMillis(-5)) },
        "maxDelay(ZERO)" to { maxDelay(Duration.ZERO) },
    )
    for ((name, cfg) in cases) {
        var n = 0
        val client = HttpClient { r -> n++; Response.builder().request(r).protocol(Protocol.HTTP_1_1).status(if (n == 1) Status.fromCode(503) else Status.fromCode(200)).build() }
        val out = try {
            val opts = HttpRetryOptions.builder().apply(cfg).build()
            val p = HttpPipelineBuilder(client).append(DefaultRetryStep(opts)).build()
            val t0 = System.nanoTime()
            val resp = p.execute(Request.builder().url("https://a.example/x").build())
            "built; status=${resp.status.code} sends=$n in ${(System.nanoTime() - t0) / 1_000_000} ms"
        } catch (t: Throwable) { "threw ${t.javaClass.simpleName}: ${t.message}" }
        println("$name -> $out")
    }
}
