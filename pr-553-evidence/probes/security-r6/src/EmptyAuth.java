import java.net.*;
import okhttp3.HttpUrl;
public class EmptyAuth {
    public static void main(String[] a) throws Exception {
        String base = "https://api.example/v1/items?page=1";
        for (String ref : new String[] {"//", "///evil.example/p", "////evil.example/p", "//?x", "https:///evil.example/p", "https://"}) {
            String u1, u2;
            try { URL u = new URL(new URL(base), ref); u1 = "URL(base,ref)=" + u.toExternalForm() + " authority=" + q(u.getAuthority()) + " host=" + q(u.getHost()) + " okhttp=" + ok(u.toExternalForm()); } catch (Exception e) { u1 = "URL(base,ref) ERR " + e.getClass().getSimpleName(); }
            try { URI x = new URI(base).resolve(ref); u2 = "URI.resolve=" + x + " host=" + x.getHost() + " toURL=" + x.toURL().toExternalForm(); } catch (Exception e) { u2 = "URI.resolve ERR " + e.getClass().getSimpleName() + ": " + e.getMessage(); }
            System.out.printf("%-26s %s%n%-26s %s%n", ref, u1, "", u2);
        }
    }
    static String q(String s) { return s == null ? "null" : "'" + s + "'"; }
    static String ok(String s) { HttpUrl h = HttpUrl.parse(s); return h == null ? "REFUSED" : h.host(); }
}
