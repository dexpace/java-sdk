import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.sse.SseStream;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
import java.time.Duration;
import java.util.Iterator;
import java.util.concurrent.TimeUnit;

/**
 * At a204323: an SSE stream over a direct OkHttp transport call (read timeout 0), the server writing event 1 and then
 * holding event 2 for 4 s (throttled body); another thread closes the SseStream 300 ms into the blocked read. Prints
 * how and when the read ends.
 */
public final class SseCloseBase {
    public static void main(String[] a) throws Exception {
        // the Okio provider is discovered through ServiceLoader
        try (MockWebServer server = new MockWebServer()) {
            String one = "data: one\n\n";
            server.enqueue(new MockResponse.Builder().setHeader("Content-Type", "text/event-stream")
                .body(new okio.Buffer().writeUtf8(one + "data: two\n\n"))
                .throttleBody(one.length(), 4, TimeUnit.SECONDS).build());
            server.start();
            OkHttpTransport t = OkHttpTransport.builder().readTimeout(Duration.ZERO).build();
            Response r = t.execute(Request.get(server.url("/sse").toString()));
            SseStream s = SseStream.from(r.getBody().source(), r);
            Iterator<?> it = s.iterator();
            System.out.println("event 1: " + it.next());
            long t0 = System.nanoTime();
            Thread closer = new Thread(() -> { try { Thread.sleep(300); s.close(); System.out.printf("close returned at %d ms%n", (System.nanoTime() - t0) / 1_000_000); } catch (Exception e) { System.out.println("close threw " + e); } });
            closer.start();
            try { Object e2 = it.hasNext() ? it.next() : null; System.out.printf("read ended at %d ms with %s%n", (System.nanoTime() - t0) / 1_000_000, e2); }
            catch (Throwable e) { System.out.printf("read ended at %d ms with %s%n", (System.nanoTime() - t0) / 1_000_000, e); }
            closer.join();
            t.close();
        }
    }
}
