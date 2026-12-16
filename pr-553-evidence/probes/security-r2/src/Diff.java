import java.net.*;
import okhttp3.HttpUrl;

public class Diff {
    static String ok(String s) { try { HttpUrl u = HttpUrl.get(s); return u.host() + " user=" + u.username(); } catch (Exception e) { return "reject " + e.getClass().getSimpleName(); } }
    static String uri(String s) { try { return String.valueOf(new URI(s).getHost()); } catch (Exception e) { return "reject " + e.getClass().getSimpleName(); } }
    public static void main(String[] a) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        URL base = new URL("https://api.example/v1/items?page=1");
        String[] refs = {
            "https://evil.example\\@api.example/v1/items?page=2",
            "//evil.example\\@api.example/v1/items?page=2",
            "https://evil.example\\\\@api.example/p",
            "https://api.example\\@evil.example/p",
            "https://a@b@api.example/p",
            "https:evil.example/p",
            "https://evil.example\t@api.example/p",
            "https://evil.example%5C@api.example/p",
        };
        for (String r : refs) {
            String shown = r.replace("\t", "<TAB>");
            String urlRes;
            try {
                URL u = new URL(base, r);
                urlRes = "URL(base,ref).host=" + u.getHost() + " userInfo=" + u.getUserInfo() + " authority=" + u.getAuthority() + " | okhttp(toExternalForm)=" + ok(u.toExternalForm()) + " | URI(toExternalForm)=" + uri(u.toExternalForm());
            } catch (Exception e) { urlRes = "URL(base,ref) reject " + e; }
            String resolve;
            try { resolve = "URI.resolve -> " + base.toURI().resolve(r); } catch (Exception e) { resolve = "URI.resolve reject " + e.getClass().getSimpleName(); }
            System.out.println(shown + "\n   " + urlRes + "\n   " + resolve);
        }
    }
}
