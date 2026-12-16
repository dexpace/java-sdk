import java.net.*;
import mockwebserver3.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;

public class JdkAuth2 {
    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        for (String mode : new String[] {"no-authenticator", "proxy-only-authenticator"}) {
            MockWebServer b = new MockWebServer(); b.start();
            b.enqueue(new MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"b\"").body("no").build());
            java.net.http.HttpClient.Builder cb = java.net.http.HttpClient.newBuilder()
                .followRedirects(java.net.http.HttpClient.Redirect.NEVER).proxy(java.net.http.HttpClient.Builder.NO_PROXY);
            if (mode.startsWith("proxy")) cb.authenticator(new Authenticator() {
                @Override protected PasswordAuthentication getPasswordAuthentication() {
                    return getRequestorType() == RequestorType.PROXY ? new PasswordAuthentication("u", "p".toCharArray()) : null;
                }
            });
            JdkHttpTransport t = JdkHttpTransport.create(cb.build());
            Request req = Request.builder().url("http://localhost:" + b.getPort() + "/x").get().setHeader("Authorization", "Bearer from-auth-plugin").build();
            try (Response r = t.execute(req)) {
                System.out.println(mode + ": status=" + r.getStatus().getCode() + " B requests=" + b.getRequestCount() + " first Authorization=" + b.takeRequest().getHeaders().get("Authorization"));
            } catch (Exception e) { System.out.println(mode + ": " + e + " B requests=" + b.getRequestCount() + (b.getRequestCount() > 0 ? " first Authorization=" + b.takeRequest().getHeaders().get("Authorization") : "")); }
            b.close();
        }
        System.exit(0);
    }
}
