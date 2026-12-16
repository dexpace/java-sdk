package probe.http.pipeline2

import probe.client.HttpClient
import probe.client.Call
import probe.client.Sender
import probe.http.request.RequestOptions
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/** Checks that a public companion `builder` on a class implementing Sender (which has a companion `of`) compiles. */
public class HttpPipeline private constructor(private val t: HttpClient) : Sender {
    @Throws(IOException::class)
    override fun send(request: Request, options: RequestOptions): Response = t.execute(request, Call.NONE)
    override fun sendAsync(request: Request, options: RequestOptions, executor: Executor): CompletableFuture<Response> = TODO()
    public companion object {
        @JvmStatic public fun builder(transport: HttpClient): Builder = Builder(transport)
    }
    public class Builder internal constructor(private val t: HttpClient) {
        public fun build(): HttpPipeline = HttpPipeline(t)
    }
}
