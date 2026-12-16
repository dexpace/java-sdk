import org.dexpace.sdk.core.client.HttpTransport;
import org.dexpace.sdk.core.http.request.Request;
import java.io.IOException;

public class CatchProbe {
    static void call(HttpTransport t, Request r) {
        try {
            t.execute(r).close();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}
