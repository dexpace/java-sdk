import java.net.*;
import java.net.http.*;
import java.time.Duration;
public class Port0 {
    public static void main(String[] a) throws Exception {
        HttpClient c = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(3)).build();
        for (String u : new String[] {"http://127.0.0.1:0/p2", "http://localhost:0/p2", "http://127.0.0.1:65536/p2"}) {
            try {
                HttpRequest r = HttpRequest.newBuilder(URI.create(u)).build();
                HttpResponse<Void> resp = c.send(r, HttpResponse.BodyHandlers.discarding());
                System.out.println(u + " -> " + resp.statusCode());
            } catch (Throwable t) { System.out.println(u + " -> " + t.getClass().getName() + ": " + t.getMessage()); }
            try { okhttp3.HttpUrl.get(u); System.out.println("  okhttp parses"); } catch (Throwable t) { System.out.println("  okhttp " + t.getClass().getSimpleName() + ": " + t.getMessage()); }
        }
    }
}
