import org.dexpace.sdk.core.instrumentation.UrlRedactor;
public class RedactValue {
    public static void main(String[] a) {
        System.out.println("java " + System.getProperty("java.version"));
        String[] v = {"//u:S3CR3T@h.example/x", "//bob@corp.com:S3CR3T@h.example/x", "wss://u:S3CR3T@h.example/x",
            "https:/u:S3CR3T@h.example/x", "https:u:S3CR3T@h.example/x", "https:///u:S3CR3T@h.example/x", "/cb?code=S3CR3T"};
        for (String s : v) System.out.println(s + " -> " + UrlRedactor.redactUrlValue(s, UrlRedactor.DEFAULT_ALLOWED));
    }
}
