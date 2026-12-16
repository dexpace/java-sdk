import java.net.*;
import java.util.*;
import okhttp3.HttpUrl;

/**
 * The SD-40 / TRUST-1 origin rule, implemented exactly as the text states it, run against hostile spellings.
 * Property checked: whenever the rule says a URL's origin equals a trust root's, OkHttp (given toExternalForm())
 * and java.net.URI (the JDK transport's toURI()) connect to the same scheme/host/port as for the trust root, or
 * refuse the URL. Also prints, per spelling, what URL.host / userInfo / OkHttp / URI read.
 */
public class OriginRule {
    static final String ALLOWED = "-._~%!$&'()*+,;=:[]";

    /** Literal reading of SD-40's list: '@' is NOT in it. */
    static String originLiteral(URL u) { return origin(u, false); }
    /** Reading where one '@' is allowed (RFC 3986's authority grammar). */
    static String originOneAt(URL u) { return origin(u, true); }

    static String origin(URL u, boolean oneAtAllowed) {
        String auth = u.getAuthority();
        if (auth == null || auth.isEmpty()) return null;
        String host = u.getHost();
        if (host == null || host.isEmpty()) return null;
        int ats = 0;
        for (int i = 0; i < auth.length(); i++) {
            char c = auth.charAt(i);
            if (c == '@') { ats++; if (!oneAtAllowed) return null; continue; }
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || ALLOWED.indexOf(c) >= 0;
            if (!ok) return null;
        }
        if (ats > 1) return null;
        String scheme = fold(u.getProtocol());
        int port = u.getPort() != -1 ? u.getPort() : (scheme.equals("https") ? 443 : scheme.equals("http") ? 80 : u.getDefaultPort());
        return scheme + "|" + fold(host) + "|" + port;
    }

    static String fold(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); b.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c); }
        return b.toString();
    }

    static String okDest(URL u) {
        try { HttpUrl h = HttpUrl.get(u.toExternalForm()); return h.scheme() + "|" + h.host() + "|" + h.port(); }
        catch (Exception e) { return "REFUSED"; }
    }

    static String uriDest(URL u) {
        try {
            URI x = u.toURI();
            if (x.getHost() == null) return "REFUSED(no host)";
            int p = x.getPort() != -1 ? x.getPort() : (x.getScheme().equalsIgnoreCase("https") ? 443 : 80);
            return x.getScheme().toLowerCase(Locale.ROOT) + "|" + x.getHost().toLowerCase(Locale.ROOT) + "|" + p;
        } catch (Exception e) { return "REFUSED"; }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        String[] roots = {"https://api.example/v1/items?page=1", "http://api.example/", "https://api.example:8443/",
            "https://[::1]/", "https://[fe80::1%25eth0]:8443/", "https://user@api.example/"};
        String[] spellings = {
            // backslashes
            "https://evil.example\\@api.example/p", "https://api.example\\@evil.example/p", "//evil.example\\@api.example/p",
            "https://api.example\\evil.example/p", "https://evil.example\\.api.example/p", "https:\\\\evil.example\\@api.example/p",
            // percent-encoded @ and others
            "https://evil.example%40api.example/p", "https://evil.example%40@api.example/p", "https://api%2Eexample/p",
            "https://evil.example%2F@api.example/p", "https://evil.example%5C@api.example/p", "https://api.example%00.evil/p",
            "https://API.EXAMPLE%2e/p",
            // two @
            "https://a@b@api.example/p", "https://evil.example@x@api.example/p", "https://api.example@@evil.example/p",
            // one @
            "https://api.example@evil.example/p", "https://evil.example@api.example/p", "https://@api.example/p",
            "https://api.example:443@evil.example/p", "https://u:p@api.example:443/p",
            // case, default port, scheme/port mixups
            "HTTPS://API.EXAMPLE/p", "https://Api.Example:443/p", "http://api.example:443/p", "https://api.example:80/p",
            "https://api.example:0443/p", "https://api.example:+443/p", "https://api.example:/p", "http://api.example:/p",
            "https://api.example:8443/p", "https://api.example:65979/p", "HTTP://API.EXAMPLE:80/",
            // trailing dots
            "https://api.example./p", "https://api.example../p",
            // IPv6 and zone ids
            "https://[::1]/p", "https://[0:0:0:0:0:0:0:1]/p", "https://[::1]:443/p", "https://[::1]x/p", "https://[::1]@api.example/p",
            "https://api.example@[::1]/p", "https://[fe80::1%25eth0]:8443/p", "https://[FE80::1%25eth0]:8443/p",
            "https://[fe80::1%25eth1]:8443/p", "https://[fe80::1%eth0]:8443/p", "https://[api.example]/p",
            "https://api.example[/p", "https://evil.example[@api.example]/p",
            // no authority / empty host
            "https:evil.example/p", "https:/evil.example/p", "https:///api.example/p", "https://:443/p",
            // reserved chars that end the authority
            "https://evil.example?@api.example/p", "https://evil.example#@api.example/p", "https://api.example#@evil.example/p",
            // non-ASCII and whitespace
            "https://ıbm.example/p", "https://api.example\t@evil.example/p", "https://evil.example\t@api.example/p",
            "https://api.example /p", " https://api.example/p ", "https://api.еxample/p",
            // sub-delims in reg-name
            "https://api.example;evil.example/p", "https://api.example,evil.example/p", "https://api.example&evil/p",
            "https://api.example'/p", "https://api.example*/p",
        };
        int violations = 0, literalNoOrigin = 0;
        for (String r : roots) {
            URL root = new URL(r);
            String ro = originOneAt(root);
            String rok = okDest(root), ruri = uriDest(root);
            System.out.println("\n== trust root " + r + " origin=" + ro + " ok=" + rok + " uri=" + ruri
                + " literalRule=" + originLiteral(root));
            for (String s : spellings) {
                URL x;
                try { x = new URL(root, s); } catch (Exception e) { continue; }
                String xo = originOneAt(x);
                if (xo == null || !xo.equals(ro)) continue;
                String xok = okDest(x), xuri = uriDest(x);
                boolean okBad = !xok.startsWith("REFUSED") && !xok.equals(rok);
                boolean uriBad = !xuri.startsWith("REFUSED") && !xuri.equals(ruri);
                if (okBad || uriBad) violations++;
                System.out.println((okBad || uriBad ? "  VIOLATION " : "  same-origin ") + show(s) + " -> ok=" + xok + " uri=" + xuri);
            }
        }
        System.out.println("\nviolations=" + violations);
        System.out.println("\n== a204323's CrossOriginRedirectMarker.isCrossOrigin (host equals ignoreCase) says same-origin, but a transport goes elsewhere");
        int baseBad = 0;
        for (String r : roots) {
            URL root = new URL(r);
            String rok = okDest(root), ruri = uriDest(root);
            for (String s : spellings) {
                URL x;
                try { x = new URL(root, s); } catch (Exception e) { continue; }
                boolean baseSame = x.getProtocol().equalsIgnoreCase(root.getProtocol())
                    && (x.getHost() == null ? "" : x.getHost()).equalsIgnoreCase(root.getHost() == null ? "" : root.getHost())
                    && (x.getPort() == -1 ? x.getDefaultPort() : x.getPort()) == (root.getPort() == -1 ? root.getDefaultPort() : root.getPort());
                if (!baseSame) continue;
                String xok = okDest(x), xuri = uriDest(x);
                boolean okBad = !xok.startsWith("REFUSED") && !xok.equals(rok);
                boolean uriBad = !xuri.startsWith("REFUSED") && !xuri.equals(ruri);
                boolean redirectReachable;
                try { new URI(s); redirectReachable = true; } catch (Exception e) { redirectReachable = false; }
                if (okBad || uriBad) { baseBad++; System.out.println("  " + r + " <- " + show(s) + " ok=" + xok + " uri=" + xuri + " newRule=" + originOneAt(x) + " LocationParsesAsURI=" + redirectReachable); }
            }
        }
        System.out.println("baseSameButElsewhere=" + baseBad);
        System.out.println("\n== per-spelling reading (resolved against https://api.example/v1/items?page=1)");
        URL base = new URL(roots[0]);
        for (String s : spellings) {
            String line;
            try {
                URL x = new URL(base, s);
                line = "host=" + show(x.getHost()) + " userInfo=" + show(String.valueOf(x.getUserInfo())) + " authority=" + show(String.valueOf(x.getAuthority()))
                    + " rule=" + originOneAt(x) + " literalRule=" + originLiteral(x) + " ok=" + okDest(x) + " uri=" + uriDest(x);
            } catch (Exception e) { line = "URL refuses: " + e.getClass().getSimpleName(); }
            System.out.println(show(s) + "\n     " + line);
        }
    }

    static String show(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) { if (c < 0x20 || c > 0x7e) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
        return b.toString();
    }
}
