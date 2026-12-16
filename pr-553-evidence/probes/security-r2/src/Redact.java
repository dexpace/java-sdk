import java.net.URL;
import org.dexpace.sdk.core.instrumentation.UrlRedactor;
public class Redact {
    public static void main(String[] a) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        String[] urls = {
            "https://user:S3CR3T@api.example/p",
            "https://bob@corp.com:S3CR3T@api.example/v1/items",
            "https://api.example/p?S3CR3T",
            "https://api.example/p?api-version=1;sig=S3CR3T",
            "https://api.example/p#S3CR3T",
            "https://evil.example\\@api.example/p?k=S3CR3T",
            "https://api.example/p?k=S3CR3T#frag",
        };
        for (String u : urls) {
            String r; try { r = UrlRedactor.redact(new URL(u)); } catch (Exception e) { r = "URL rejects: " + e.getClass().getSimpleName(); }
            System.out.println((r.contains("S3CR3T") ? "LEAK  " : "ok    ") + u + "  ->  " + r);
        }
        for (String v : new String[] {"wss://u:S3CR3T@h/x", "/next?token=S3CR3T", "https://bob@corp.com:S3CR3T@api.example/v1"}) {
            String r = UrlRedactor.redactUrlValue(v);
            System.out.println((r.contains("S3CR3T") ? "LEAK  " : "ok    ") + "redactUrlValue(" + v + ")  ->  " + r);
        }
    }
}
