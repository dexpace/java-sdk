import java.net.*;
import okhttp3.HttpUrl;
import org.dexpace.sdk.core.instrumentation.UrlRedactor;

/** http(s) URLs with no authority: what URL, OkHttp, the redactor and the JDK transport make of their userinfo. */
public class NoAuthority {
    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        String[] specs = {"https:user:S3CR3T@api.example/p", "https:/user:S3CR3T@api.example/p",
            "https:\\\\user:S3CR3T@api.example/p", "https:///user:S3CR3T@api.example/p", "https://user:S3CR3T@api.example/p"};
        for (String s : specs) {
            System.out.println(s);
            URL u;
            try { u = new URL(s); } catch (Exception e) { System.out.println("   URL refuses: " + e); continue; }
            System.out.println("   URL authority=" + u.getAuthority() + " host='" + u.getHost() + "' userInfo=" + u.getUserInfo() + " path=" + u.getPath());
            try { HttpUrl h = HttpUrl.get(u.toExternalForm()); System.out.println("   OkHttp host=" + h.host() + " username=" + h.username() + " password=" + h.password() + " encodedPath=" + h.encodedPath()); }
            catch (Exception e) { System.out.println("   OkHttp refuses: " + e.getMessage()); }
            System.out.println("   UrlRedactor.redact=" + UrlRedactor.redact(u));
            System.out.println("   URI.resolve from https://api.example/v1/ -> " + tryResolve(s));
        }
        System.exit(0);
    }
    static String tryResolve(String s) { try { URI r = new URI("https://api.example/v1/").resolve(s); return r + " (opaque=" + r.isOpaque() + ")"; } catch (Exception e) { return "refused " + e.getClass().getSimpleName(); } }
}
