import java.util.*;
import mockwebserver3.*;
import org.dexpace.sdk.core.auth.KeyCredential;
import org.dexpace.sdk.core.http.common.HttpHeaderName;
import org.dexpace.sdk.core.http.pipeline.*;
import org.dexpace.sdk.core.http.pipeline.steps.KeyCredentialAuthStep;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.pagination.*;
import org.dexpace.sdk.core.client.HttpClient;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;
import org.dexpace.sdk.core.io.Io;
import org.dexpace.sdk.io.OkioIoProvider;
import okhttp3.tls.*;
import okhttp3.OkHttpClient;

public class LinkLeak {
    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version") + " transport=" + args[0]);
        HeldCertificate cert = new HeldCertificate.Builder().addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1").build();
        HandshakeCertificates server = new HandshakeCertificates.Builder().heldCertificate(cert).build();
        HandshakeCertificates client = new HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate()).build();
        MockWebServer a = new MockWebServer(); a.useHttps(server.sslSocketFactory()); a.start();
        MockWebServer b = new MockWebServer(); b.useHttps(server.sslSocketFactory()); b.start();
        String next = "https://127.0.0.1:" + b.getPort() + "\\@localhost:" + a.getPort() + "/p2";
        a.enqueue(new MockResponse.Builder().code(200).addHeader("Link", "<" + next + ">; rel=\"next\"").body("a").build());
        a.enqueue(new MockResponse.Builder().code(200).body("a2").build());
        b.enqueue(new MockResponse.Builder().code(200).body("b").build());
        HttpClient t = args[0].equals("okhttp") ? OkHttpTransport.create(new OkHttpClient.Builder().sslSocketFactory(client.sslSocketFactory(), client.trustManager()).proxy(java.net.Proxy.NO_PROXY).build()) : JdkHttpTransport.create(java.net.http.HttpClient.newBuilder().sslContext(client.sslContext()).proxy(java.net.http.HttpClient.Builder.NO_PROXY).build());
        HttpPipeline p = new HttpPipelineBuilder(t)
            .append(new KeyCredentialAuthStep(new KeyCredential("secret-key", HttpHeaderName.fromString("X-Api-Key"))))
            .build();
        Request first = Request.builder().url("https://localhost:" + a.getPort() + "/p1").get().build();
        LinkHeaderPaginationStrategy<String> s = new LinkHeaderPaginationStrategy<>(r -> Collections.singletonList("item"));
        Paginator<String> pg = new Paginator<>(p, first, s, 2L);
        try { for (String item : pg.iterateAll()) { } } catch (Exception e) { System.out.println("walk failed: " + e); }
        System.out.println("A requests=" + a.getRequestCount() + " B requests=" + b.getRequestCount());
        for (int i = 0; i < a.getRequestCount(); i++) { RecordedRequest r = a.takeRequest(); System.out.println("A got " + r.getTarget() + " X-Api-Key=" + r.getHeaders().get("X-Api-Key")); }
        for (int i = 0; i < b.getRequestCount(); i++) { RecordedRequest r = b.takeRequest(); System.out.println("B got " + r.getTarget() + " X-Api-Key=" + r.getHeaders().get("X-Api-Key")); }
        java.net.URL u = new java.net.URL(new java.net.URL(first.getUrl().toExternalForm()), next);
        System.out.println("java.net.URL of the next link: host=" + u.getHost() + " port=" + u.getPort() + " (A is localhost:" + a.getPort() + ")");
        a.close(); b.close(); t.close();
        System.exit(0);
    }
}
