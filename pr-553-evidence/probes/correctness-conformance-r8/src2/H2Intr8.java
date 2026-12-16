import mockwebserver3.*;
import okhttp3.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
public class H2Intr8 { public static void main(String[] a) throws Exception {
  for (boolean h2 : new boolean[]{true, false}) {
    MockWebServer s = new MockWebServer();
    if (h2) s.setProtocols(Collections.singletonList(Protocol.H2_PRIOR_KNOWLEDGE));
    s.start();
    OkHttpClient c = new OkHttpClient.Builder().protocols(h2 ? Collections.singletonList(Protocol.H2_PRIOR_KNOWLEDGE) : Collections.singletonList(Protocol.HTTP_1_1)).build();
    // warm the connection so the interrupt lands in the stream wait, not the connect
    s.enqueue(new MockResponse.Builder().code(204).build());
    s.enqueue(new MockResponse.Builder().code(200).body("ok").headersDelay(1500, TimeUnit.MILLISECONDS).build());
    // reorder: first two quick requests
    Thread me = Thread.currentThread();
    long t0 = System.nanoTime(); String out;
    MockWebServer dummy = null;
    try (okhttp3.Response w = c.newCall(new okhttp3.Request.Builder().url(s.url("/warm")).build()).execute()) { }
    catch (Exception e) { }
    final long[] ti = new long[1];
    final long base = System.nanoTime();
    new Thread(() -> { try { Thread.sleep(300); } catch (InterruptedException ie) { } ti[0] = System.nanoTime(); me.interrupt(); }).start();
    t0 = base;
    try (okhttp3.Response r = c.newCall(new okhttp3.Request.Builder().url(s.url("/held")).build()).execute()) { out = "status=" + r.code(); }
    catch (Exception e) { out = e.getClass().getName() + ": " + e.getMessage(); }
    boolean flag = Thread.interrupted();
    Thread.sleep(400); Thread.interrupted();
    System.out.println((h2 ? "h2c" : "http/1.1") + " -> " + out + " after " + (System.nanoTime() - t0) / 1000000 + " ms, flag=" + flag + ", interrupt sent at " + (ti[0] - t0) / 1000000 + " ms");
    s.close();
  }
  System.exit(0);
}}
