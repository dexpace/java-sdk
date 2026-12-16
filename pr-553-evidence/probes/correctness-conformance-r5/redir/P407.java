import mockwebserver3.*;
import java.net.*;
import java.net.http.*;
import java.util.concurrent.TimeUnit;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;
public class P407 { public static void main(String[] a) throws Exception {
  MockWebServer proxy = new MockWebServer(); proxy.start();
  InetSocketAddress pa = new InetSocketAddress("localhost", proxy.getPort());
  // A: bare java.net.http
  proxy.enqueue(new MockResponse.Builder().inTunnel().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"p\"").body("denied").build());
  HttpClient c = HttpClient.newBuilder().proxy(ProxySelector.of(pa)).build();
  try {
    HttpResponse<java.io.InputStream> r = c.send(HttpRequest.newBuilder(URI.create("https://origin.invalid:4443/x")).build(), HttpResponse.BodyHandlers.ofInputStream());
    System.out.println("A bare jdk: status=" + r.statusCode() + " body=" + r.body() + " PA=" + r.headers().firstValue("Proxy-Authenticate").orElse(null));
  } catch (Exception e) { System.out.println("A bare jdk: EX " + e); }
  System.out.println("  proxy saw: " + proxy.takeRequest(1, TimeUnit.SECONDS).getRequestLine());
  // B: a204323 JdkHttpTransport BYO
  proxy.enqueue(new MockResponse.Builder().inTunnel().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"p\"").body("denied").build());
  try (Response r = JdkHttpTransport.create(c).execute(Request.Companion.get("https://origin.invalid:4443/x"))) {
    System.out.println("B base JdkHttpTransport: status=" + r.getStatus().getCode());
  } catch (Throwable e) { System.out.println("B base JdkHttpTransport: " + e); }
  proxy.takeRequest(1, TimeUnit.SECONDS);
  // C: OkHttp BYO with proxy, no creds
  proxy.enqueue(new MockResponse.Builder().inTunnel().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"p\"").body("denied").build());
  okhttp3.OkHttpClient ok = new okhttp3.OkHttpClient.Builder().proxy(new Proxy(Proxy.Type.HTTP, pa)).build();
  try (Response r = OkHttpTransport.create(ok).execute(Request.Companion.get("https://origin.invalid:4443/x"))) {
    System.out.println("C base OkHttpTransport: status=" + r.getStatus().getCode());
  } catch (Throwable e) { System.out.println("C base OkHttpTransport: " + e + " cause=" + e.getCause()); }
  RecordedRequest rr; while ((rr = proxy.takeRequest(300, TimeUnit.MILLISECONDS)) != null) System.out.println("  proxy saw: " + rr.getRequestLine());
  // D: plain HTTP proxy (no tunnel) answering 407
  proxy.enqueue(new MockResponse.Builder().code(407).addHeader("Proxy-Authenticate", "Basic realm=\"p\"").body("denied").build());
  try (Response r = JdkHttpTransport.create(c).execute(Request.Companion.get("http://origin.invalid/x"))) {
    System.out.println("D base JdkHttpTransport plain proxy: status=" + r.getStatus().getCode());
  } catch (Throwable e) { System.out.println("D base JdkHttpTransport plain proxy: " + e); }
  proxy.takeRequest(1, TimeUnit.SECONDS);
  // E: caller-set Proxy-Authorization, OkHttp direct to an origin
  MockWebServer origin = new MockWebServer(); origin.start();
  origin.enqueue(new MockResponse.Builder().code(200).build());
  okhttp3.OkHttpClient direct = new okhttp3.OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build();
  Request req = Request.Companion.get("http://localhost:" + origin.getPort() + "/e").newBuilder().setHeader("Proxy-Authorization", "Bearer planted").build();
  try (Response r = OkHttpTransport.create(direct).execute(req)) { System.out.println("E okhttp direct: status=" + r.getStatus().getCode()); }
  System.out.println("  origin saw Proxy-Authorization=" + origin.takeRequest(1, TimeUnit.SECONDS).getHeaders().get("Proxy-Authorization"));
  origin.enqueue(new MockResponse.Builder().code(200).build());
  HttpClient directJdk = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
  try (Response r = JdkHttpTransport.create(directJdk).execute(req)) { System.out.println("E jdk direct: status=" + r.getStatus().getCode()); } catch (Throwable e) { System.out.println("E jdk direct: " + e); }
  RecordedRequest o2 = origin.takeRequest(1, TimeUnit.SECONDS);
  System.out.println("  origin saw Proxy-Authorization=" + (o2 == null ? "no request" : o2.getHeaders().get("Proxy-Authorization")));
  proxy.close(); origin.close(); System.exit(0);
}}
