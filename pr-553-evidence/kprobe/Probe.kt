package probe
import java.io.IOException
class Request
class Response
class RequestOptions
interface Sender {
    @Throws(IOException::class) fun send(request: Request, options: RequestOptions): Response
}
suspend fun Sender.send(request: Request, options: RequestOptions): Response = TODO()
suspend fun caller(s: Sender, r: Request, o: RequestOptions): Response = s.send(r, o)
