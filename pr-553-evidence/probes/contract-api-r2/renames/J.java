import org.dexpace.sdk.core.Builder;
import org.dexpace.sdk.core.config.Configuration2;
import org.dexpace.sdk.core.http.request.Request2;
final class J {
    static Object f() {
        Request2.Builder rb = Request2.builder().url("https://a.example");
        Builder<Request2> generic = rb;                         // the root-package contract beside the nested name
        Configuration2.Builder cb = new Configuration2.Builder().put("k", "v");
        Builder<Configuration2> g2 = cb;
        return generic.build().newBuilder().build().equals(g2.build().newBuilder().build());
    }
}
