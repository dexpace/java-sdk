import java.net.*; import java.util.*; import java.util.concurrent.*;
import mockwebserver3.*; import okhttp3.*;
public class OkInt {
  static String run(OkHttpClient c, String url, boolean interruptBefore, long interruptAfterMs) {
    Thread me = Thread.currentThread();
    ScheduledExecutorService s = Executors.newSingleThreadScheduledExecutor();
    if (interruptBefore) me.interrupt(); else s.schedule(me::interrupt, interruptAfterMs, TimeUnit.MILLISECONDS);
    long t0 = System.nanoTime(); String r;
    try (Response resp = c.newCall(new Request.Builder().url(url).build()).execute()) { r = "response " + resp.code() + " " + resp.protocol(); }
    catch (Throwable t) { r = t.getClass().getName() + ": " + t.getMessage(); }
    long ms = (System.nanoTime() - t0) / 1_000_000;
    boolean flag = Thread.interrupted(); s.shutdownNow();
    return r + " flag=" + flag + " " + ms + "ms";
  }
  public static void main(String[] a) throws Exception {
    // HTTP/1.1
    MockWebServer srv = new MockWebServer(); srv.start();
    for (int i = 0; i < 4; i++) srv.enqueue(new MockResponse.Builder().body("ok").build());
    String url = srv.url("/p").toString();
    System.out.println("h1 fresh, interrupted before: " + run(new OkHttpClient(), url, true, 0));
    OkHttpClient pooled = new OkHttpClient();
    System.out.println("h1 warm-up: " + run(pooled, url, false, 60_000));
    System.out.println("h1 pooled, interrupted before: " + run(pooled, url, true, 0));
    srv.close();
    // h2 prior knowledge
    MockWebServer h2 = new MockWebServer(); h2.setProtocols(Arrays.asList(Protocol.H2_PRIOR_KNOWLEDGE)); h2.start();
    h2.enqueue(new MockResponse.Builder().body("ok").build());
    h2.enqueue(new MockResponse.Builder().body("ok").build());
    h2.enqueue(new MockResponse.Builder().headersDelay(1500, TimeUnit.MILLISECONDS).body("ok").build());
    h2.enqueue(new MockResponse.Builder().body("ok").build());
    String u2 = h2.url("/p").toString();
    OkHttpClient c2 = new OkHttpClient.Builder().protocols(Arrays.asList(Protocol.H2_PRIOR_KNOWLEDGE)).build();
    System.out.println("h2 fresh, interrupted before: " + run(c2, u2, true, 0));
    System.out.println("h2 warm-up: " + run(c2, u2, false, 60_000));
    System.out.println("h2 pooled, interrupted 300 ms into a 1.5 s header hold: " + run(c2, u2, false, 300));
    System.out.println("h2 pooled, interrupted before: " + run(c2, u2, true, 0));
    h2.close();
    // TCP connect held: a listener with a full backlog that never accepts
    ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
    List<Socket> fill = new ArrayList<>();
    for (int i = 0; i < 3; i++) { Socket so = new Socket(); try { so.connect(new InetSocketAddress(ss.getInetAddress(), ss.getLocalPort()), 300); fill.add(so); } catch (Exception e) { System.out.println("fill " + i + ": " + e); } }
    OkHttpClient slow = new OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build();
    System.out.println("connect held, interrupted at 300 ms: " + run(slow, "http://127.0.0.1:" + ss.getLocalPort() + "/p", false, 300));
    OkHttpClient noFf = new OkHttpClient.Builder().fastFallback(false).connectTimeout(2, TimeUnit.SECONDS).build();
    System.out.println("connect held, fastFallback off, interrupted at 300 ms: " + run(noFf, "http://127.0.0.1:" + ss.getLocalPort() + "/p", false, 300));
    MockWebServer srv3 = new MockWebServer(); srv3.start(); srv3.enqueue(new MockResponse.Builder().body("ok").build());
    System.out.println("h1 fresh, fastFallback off, interrupted before: " + run(new OkHttpClient.Builder().fastFallback(false).build(), srv3.url("/p").toString(), true, 0));
    srv3.close();
    System.exit(0);
  }
}
