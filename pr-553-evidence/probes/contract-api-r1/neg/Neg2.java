import org.dexpace.sdk.core.client.*;
import org.dexpace.sdk.core.http.request.*;
import org.dexpace.sdk.core.http.response.*;
import org.dexpace.sdk.core.http.pipeline.*;
import org.dexpace.sdk.core.instrumentation.*;
import java.time.Duration;
class Neg2 {
    void send(Sender s, Request r) { s.send(r); }
    void sleep(Call c) { c.sleep(Duration.ZERO); }
    void proceed(Chain ch, Request r) { ch.proceed(r); }
    void buffered(Response r) { ResponseExtensions.buffered(r, 1L); }
    void exec(HttpClient t, Request r) { t.execute(r); }
    void restore(Restorer x) { try (AutoCloseable a = x.restore()) { } }
}
