package neg.c
public class Request
public class Response
public class RequestOptions
public fun interface Sender {
    public fun send(request: Request, options: RequestOptions): Response
}
public suspend fun Sender.send(request: Request, options: RequestOptions): Response = TODO()
