package probe4
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
class Request
class Response
class RequestOptions
fun interface HttpClient : AutoCloseable {
    @Throws(IOException::class) fun execute(request: Request): Response
    override fun close() {}
}
fun interface Sender {
    @Throws(IOException::class) fun send(request: Request, options: RequestOptions): Response
    fun sendAsync(request: Request, options: RequestOptions, executor: Executor): CompletableFuture<Response> =
        CompletableFuture.supplyAsync({ send(request, options) }, executor)
    companion object { @JvmStatic fun of(t: HttpClient): Sender = Sender { r, _ -> t.execute(r) } }
}
