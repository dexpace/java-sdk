package probe2
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
class Request
class Response
class RequestOptions { companion object { val EMPTY = RequestOptions() } }
fun interface Sender {
    @Throws(IOException::class) fun send(request: Request, options: RequestOptions): Response
    fun sendAsync(request: Request, options: RequestOptions, executor: Executor): CompletableFuture<Response> =
        CompletableFuture.supplyAsync({ send(request, options) }, executor)
}
class HttpPipeline : Sender {
    override fun send(request: Request, options: RequestOptions): Response = Response()
    fun sendAsync(request: Request, options: RequestOptions = RequestOptions.EMPTY, executor: Executor? = null): CompletableFuture<Response> = TODO()
}
