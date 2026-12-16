package neg.a
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
public class Request
public class Response
public class RequestOptions
public fun interface Sender {
    public fun send(request: Request, options: RequestOptions): Response
    public fun sendAsync(request: Request, options: RequestOptions, executor: Executor): CompletableFuture<Response> = TODO()
}
public class HttpPipeline : Sender {
    override fun send(request: Request, options: RequestOptions): Response = TODO()
    public fun sendAsync(request: Request, options: RequestOptions = RequestOptions(), executor: Executor? = null): CompletableFuture<Response> = TODO()
}
