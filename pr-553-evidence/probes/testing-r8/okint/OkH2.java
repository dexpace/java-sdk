import java.util.*; import java.util.concurrent.*;
import mockwebserver3.*; import okhttp3.*;
public class OkH2 {
  public static void main(String[] a) throws Exception {
    for (Protocol p : new Protocol[]{Protocol.HTTP_1_1, Protocol.H2_PRIOR_KNOWLEDGE}) {
      MockWebServer srv = new MockWebServer(); srv.setProtocols(Arrays.asList(p)); srv.start();
      srv.enqueue(new MockResponse.Builder().body("ok").build());
      srv.enqueue(new MockResponse.Builder().headersDelay(1500, TimeUnit.MILLISECONDS).body("ok").build());
      OkHttpClient c = new OkHttpClient.Builder().protocols(p == Protocol.HTTP_1_1 ? Arrays.asList(Protocol.HTTP_1_1) : Arrays.asList(p)).build();
      try (Response r = c.newCall(new Request.Builder().url(srv.url("/p")).build()).execute()) { r.body().string(); }
      Thread me = Thread.currentThread(); ScheduledExecutorService s = Executors.newSingleThreadScheduledExecutor();
      s.schedule(me::interrupt, 300, TimeUnit.MILLISECONDS);
      long t0 = System.nanoTime(); String out;
      try (Response r = c.newCall(new Request.Builder().url(srv.url("/p")).build()).execute()) { out = "response " + r.code(); }
      catch (Throwable t) { out = t.getClass().getName() + ": " + t.getMessage(); }
      System.out.println(p + " pooled, interrupted 300 ms into a 1.5 s header hold: " + out + " flag=" + Thread.interrupted() + " " + (System.nanoTime() - t0) / 1_000_000 + "ms");
      s.shutdownNow(); srv.close();
    }
    System.exit(0);
  }
}
