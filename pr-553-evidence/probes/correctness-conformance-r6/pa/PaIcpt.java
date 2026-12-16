import mockwebserver3.*;
import okhttp3.*;
import okhttp3.tls.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

public class PaIcpt {
  static List<String> seen = Collections.synchronizedList(new ArrayList<>());
  static Interceptor strip = chain -> {
    Request r = chain.request();
    Connection c = chain.connection();
    if (c != null && c.route().requiresTunnel() && r.header("Proxy-Authorization") != null) {
      r = r.newBuilder().removeHeader("Proxy-Authorization").build();
    }
    return chain.proceed(r);
  };
  static Interceptor rec = chain -> { seen.add("icpt:" + chain.request().method() + " " + chain.request().url() + " PA=" + chain.request().header("Proxy-Authorization")); return chain.proceed(chain.request()); };

  public static void main(String[] a) throws Exception {
    HeldCertificate cert = new HeldCertificate.Builder().addSubjectAlternativeName("localhost").addSubjectAlternativeName("origin.test").build();
    HandshakeCertificates server = new HandshakeCertificates.Builder().heldCertificate(cert).build();
    HandshakeCertificates client = new HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate()).build();
    for (String proto : new String[]{"h1", "h2"}) {
      // (a) direct https
      MockWebServer origin = new MockWebServer();
      origin.useHttps(server.sslSocketFactory());
      if (proto.equals("h2")) origin.setProtocols(Arrays.asList(Protocol.HTTP_2, Protocol.HTTP_1_1));
      origin.start();
      origin.enqueue(new MockResponse.Builder().body("ok").build());
      OkHttpClient c = new OkHttpClient.Builder().protocols(proto.equals("h1") ? Arrays.asList(Protocol.HTTP_1_1) : Arrays.asList(Protocol.HTTP_2, Protocol.HTTP_1_1)).sslSocketFactory(client.sslSocketFactory(), client.trustManager())
        .addNetworkInterceptor(rec).addNetworkInterceptor(strip).build();
      try (Response r = c.newCall(new Request.Builder().url(origin.url("/direct")).header("Proxy-Authorization", "Bearer planted").build()).execute()) { r.body().string(); System.out.println(proto + " direct-https: protocol=" + r.protocol()); }
      RecordedRequest rr = origin.takeRequest(2, TimeUnit.SECONDS);
      System.out.println("  origin got " + rr.getTarget() + " PA=" + rr.getHeaders().get("Proxy-Authorization"));
      origin.close();
      // (b) https via tunnelling proxy
      MockWebServer proxy = new MockWebServer();
      proxy.useHttps(server.sslSocketFactory());
      if (proto.equals("h2")) proxy.setProtocols(Arrays.asList(Protocol.HTTP_2, Protocol.HTTP_1_1));
      proxy.start();
      proxy.enqueue(new MockResponse.Builder().inTunnel().build());
      proxy.enqueue(new MockResponse.Builder().body("ok").build());
      OkHttpClient cp = c.newBuilder().proxy(proxy.getProxyAddress()).hostnameVerifier((h, s) -> true).build();
      try (Response r = cp.newCall(new Request.Builder().url("https://origin.test/tunnel").header("Proxy-Authorization", "Bearer planted").build()).execute()) { r.body().string(); System.out.println(proto + " tunnel: protocol=" + r.protocol()); }
      RecordedRequest c1 = proxy.takeRequest(2, TimeUnit.SECONDS);
      RecordedRequest c2 = proxy.takeRequest(2, TimeUnit.SECONDS);
      System.out.println("  proxy got " + c1.getMethod() + " " + c1.getTarget() + " PA=" + c1.getHeaders().get("Proxy-Authorization"));
      System.out.println("  in-tunnel got " + (c2 == null ? null : c2.getMethod() + " " + c2.getTarget() + " PA=" + c2.getHeaders().get("Proxy-Authorization")));
      proxy.close();
    }
    // (c) http via plain proxy
    MockWebServer plain = new MockWebServer();
    plain.start();
    plain.enqueue(new MockResponse.Builder().body("ok").build());
    OkHttpClient c = new OkHttpClient.Builder().proxy(plain.getProxyAddress()).addNetworkInterceptor(rec).addNetworkInterceptor(strip).build();
    try (Response r = c.newCall(new Request.Builder().url("http://origin.test/plain").header("Proxy-Authorization", "Bearer planted").build()).execute()) { r.body().string(); }
    RecordedRequest p1 = plain.takeRequest(2, TimeUnit.SECONDS);
    System.out.println("plain-proxy got " + p1.getMethod() + " " + p1.getTarget() + " PA=" + p1.getHeaders().get("Proxy-Authorization"));
    plain.close();
    // (d) direct http
    MockWebServer d = new MockWebServer(); d.start(); d.enqueue(new MockResponse.Builder().body("ok").build());
    OkHttpClient cd = new OkHttpClient.Builder().addNetworkInterceptor(rec).addNetworkInterceptor(strip).build();
    try (Response r = cd.newCall(new Request.Builder().url(d.url("/dh")).header("Proxy-Authorization", "Bearer planted").build()).execute()) { r.body().string(); }
    RecordedRequest d1 = d.takeRequest(2, TimeUnit.SECONDS);
    System.out.println("direct-http got " + d1.getTarget() + " PA=" + d1.getHeaders().get("Proxy-Authorization"));
    d.close();
    for (String s : seen) System.out.println(s);
  }
}
