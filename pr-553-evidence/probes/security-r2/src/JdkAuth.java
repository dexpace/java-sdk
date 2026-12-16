import java.net.*;
import mockwebserver3.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;

public class JdkAuth {
    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        for (String mode : new String[] {"no-header", "caller-Authorization-header"}) {
            MockWebServer b = new MockWebServer(); b.start();
            b.enqueue(new MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"b\"").body("no").build());
            b.enqueue(new MockResponse.Builder().code(200).body("ok").build());
            final String[] asked = new String[1];
            java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                .proxy(java.net.http.HttpClient.Builder.NO_PROXY)
                .authenticator(new Authenticator() {
                    @Override protected PasswordAuthentication getPasswordAuthentication() {
                        asked[0] = getRequestorType() + " host=" + getRequestingHost() + " url=" + getRequestingURL();
                        return new PasswordAuthentication("app-user", "app-password".toCharArray());
                    }
                }).build();
            JdkHttpTransport t = JdkHttpTransport.create(client);
            Request.RequestBuilder rb = Request.builder().url("http://localhost:" + b.getPort() + "/after-hop").get();
            if (mode.startsWith("caller")) rb.setHeader("Authorization", "Bearer x");
            try (Response r = t.execute(rb.build())) {
                System.out.println(mode + ": status seen by the SDK=" + r.getStatus().getCode() + " B requests=" + b.getRequestCount() + " authenticator asked: " + asked[0]);
            }
            for (int i = 0, n = b.getRequestCount(); i < n; i++) {
                RecordedRequest rr = b.takeRequest();
                System.out.println("   B request " + (i + 1) + " Authorization=" + rr.getHeaders().get("Authorization"));
            }
            b.close();
        }
        System.exit(0);
    }
}
