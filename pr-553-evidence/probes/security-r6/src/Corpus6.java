import java.net.*;
import java.util.*;
import okhttp3.HttpUrl;
import org.dexpace.sdk.core.instrumentation.UrlRedactor;

/**
 * The differential corpus as the design states it: rows generated from RFC 3986 §3.2's authority grammar and from each
 * hostile class found so far, resolved against seven trust roots through URL(root, spelling). Oracles: OkHttp HttpUrl
 * (toExternalForm) and java.net.URI read as SD-29's adapter reads it. Rules: SD-40 origin, SD-41 userinfo strip, and a
 * model of SD-70's redactor; plus each plant. Also runs a204323's real UrlRedactor over the redaction rows.
 */
public class Corpus6 {
    static final String SECRET = "S3CR3TU";
    static final String SUFFIX = "?api-version=1;sig=S3CR3TS&token=S3CR3TQ&API_KEY=S3CR3TK#k=S3CR3TF";
    static final String[] TOKENS = {"S3CR3TU", "S3CR3TS", "S3CR3TQ", "S3CR3TK", "S3CR3TF"};
    static String cur = SECRET;
    /** True when some planted token the output holds is read by a parser outside the path. */
    static boolean leaks(String out, String text, URL base) {
        for (String t : TOKENS) { if (out.contains(t)) { cur = t; if (live(text, base)) return true; } }
        return false;
    }
    static final String RFC_AUTH = "-._~%!$&'()*+,;=:[]@";

    // ---------- SD-40 and its plants ----------
    static String plant = "none";
    static int LIMIT = Integer.getInteger("limit", 12);

    static String origin(URL u) {
        String auth = u.getAuthority();
        String host = u.getHost();
        if (!plant.startsWith("noScan")) {
            if (auth == null || auth.isEmpty()) return null;
            if (host == null || host.isEmpty()) return null;
            int ats = 0;
            for (int i = 0; i < auth.length(); i++) {
                char c = auth.charAt(i);
                if (c == '@') { ats++; continue; }
                boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || RFC_AUTH.indexOf(c) >= 0;
                if (!ok) return null;
            }
            // SD-40 as written: no '@' count (URL reads an empty host for two '@', so the clause above decides it);
            // -Dcount=true restores the count to show it changes nothing
            if (ats > 1 && Boolean.getBoolean("count")) return null;
        } else {
            if (host == null || host.isEmpty()) return null;
        }
        String scheme = asciiFold(u.getProtocol());
        int port = u.getPort() != -1 ? u.getPort() : (scheme.equals("https") ? 443 : scheme.equals("http") ? 80 : -1);
        String h = host;
        if (plant.endsWith("ignoreCase")) h = charFold(host); // String.equalsIgnoreCase per char, as Kotlin equals(ignoreCase = true)
        else if (plant.endsWith("idn")) { try { h = IDN.toASCII(host).toLowerCase(Locale.ROOT); } catch (Exception e) { return null; } }
        else h = asciiFold(host);
        return scheme + "|" + h + "|" + port;
    }

    static String charFold(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) b.append(Character.toLowerCase(Character.toUpperCase(s.charAt(i))));
        return b.toString();
    }

    static String asciiFold(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); b.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c); }
        return b.toString();
    }

    // ---------- SD-41 userinfo and strip ----------
    static URL strip(URL u) throws Exception {
        String auth = u.getAuthority();
        if (auth == null) return u;
        String after;
        if (plant.equals("userInfoField")) {
            if (u.getUserInfo() == null) return u;
            after = auth.substring(u.getUserInfo().length() + 1);
        } else {
            int at = auth.lastIndexOf('@');
            if (at < 0) return u;
            after = auth.substring(at + 1);
        }
        String file = u.getFile() + (u.getRef() != null ? "#" + u.getRef() : "");
        return new URL(u.getProtocol() + "://" + after + file);
    }

    // ---------- oracles ----------
    static String ok(String s) {
        HttpUrl h = HttpUrl.parse(s);
        return h == null ? "REFUSED" : h.scheme() + "|" + h.host() + "|" + h.port();
    }
    static String okUser(String s) {
        HttpUrl h = HttpUrl.parse(s);
        return h == null ? "" : h.username() + ":" + h.password();
    }
    static String uri(String s) {
        try {
            URI x = new URI(s);
            if (x.getHost() == null) return "REFUSED";
            String sch = x.getScheme().toLowerCase(Locale.ROOT);
            int p = x.getPort() != -1 ? x.getPort() : (sch.equals("https") ? 443 : 80);
            return sch + "|" + x.getHost().toLowerCase(Locale.ROOT) + "|" + p;
        } catch (Exception e) { return "REFUSED"; }
    }
    static String uriUser(String s) {
        try { URI x = new URI(s); return x.getHost() == null ? null : x.getRawUserInfo(); } catch (Exception e) { return null; }
    }

    // ---------- which parsers read the planted secret outside the path ----------
    static boolean live(String text, URL base) {
        HttpUrl h = HttpUrl.parse(text);
        if (h == null && base != null) { HttpUrl b = HttpUrl.parse(base.toExternalForm()); if (b != null) h = b.resolve(text); }
        if (h != null) {
            if ((h.username() + ":" + h.password()).contains(cur)) return true;
            for (int i = 0; i < h.querySize(); i++) { String n = h.queryParameterName(i), v = h.queryParameterValue(i); if (v != null && v.contains(cur) && !(n.equalsIgnoreCase("api-version") && v.indexOf(';') < 0)) return true; }
            if (h.fragment() != null && h.fragment().contains(cur)) return true;
        }
        try { URI x = new URI(text); if (has(x.getRawUserInfo()) || has(x.getRawQuery()) && liveQuery(x.getRawQuery()) || has(x.getRawFragment())) return true; } catch (Exception ignored) { }
        try { URL x = base == null ? new URL(text) : new URL(base, text); if (has(x.getUserInfo()) || has(x.getQuery()) && liveQuery(x.getQuery()) || has(x.getRef())) return true;
              if (x.getAuthority() != null && x.getAuthority().lastIndexOf('@') >= 0 && x.getAuthority().substring(0, x.getAuthority().lastIndexOf('@')).contains(cur)) return true; } catch (Exception ignored) { }
        return false;
    }
    static boolean has(String s) { return s != null && s.contains(cur); }
    static boolean liveQuery(String q) {
        for (String p : q.split("&")) { int eq = p.indexOf('='); String n = eq < 0 ? p : p.substring(0, eq), v = eq < 0 ? "" : p.substring(eq + 1);
            if (v.contains(cur) && !(n.equalsIgnoreCase("api-version") && v.indexOf(';') < 0)) return true; }
        return false;
    }

    // ---------- SD-70 redactor model ----------
    static final String SENTINEL = "[malformed url]";
    static String model(URL u) {
        String scheme = u.getProtocol().toLowerCase(Locale.ROOT);
        String auth = u.getAuthority();
        boolean http = scheme.equals("http") || scheme.equals("https");
        boolean noAuthority = auth == null || auth.isEmpty();
        if (http && noAuthority && !plant.equals("redactorNoAuthorityVerbatim")) return SENTINEL;
        if (http && plant.equals("redactorEmptyHostSentinel") && (u.getHost() == null || u.getHost().isEmpty())) return SENTINEL;
        StringBuilder b = new StringBuilder(u.getProtocol()).append(':');
        if (!noAuthority) {
            b.append("//");
            int at = plant.equals("redactorUserInfoField") ? (u.getUserInfo() == null ? -1 : u.getUserInfo().length()) : auth.lastIndexOf('@');
            if (at >= 0) b.append("***:***@").append(auth.substring(at + 1)); else b.append(auth);
        }
        b.append(u.getPath());
        if (u.getQuery() != null) b.append('?').append(pairs(u.getQuery()));
        if (u.getRef() != null) b.append('#').append(u.getRef().indexOf('=') >= 0 ? pairs(u.getRef()) : u.getRef());
        return b.toString();
    }
    static String pairs(String q) {
        StringBuilder b = new StringBuilder();
        for (String p : q.split("&", -1)) {
            if (b.length() > 0) b.append('&');
            int eq = p.indexOf('=');
            if (eq < 0) { b.append(p); continue; }
            String name = p.substring(0, eq);
            String value = p.substring(eq + 1);
            boolean keep = name.toLowerCase(Locale.ROOT).equals("api-version") && (plant.equals("semicolon") || value.indexOf(';') < 0);
            b.append(name).append('=').append(keep ? value : "***");
        }
        return b.toString();
    }
    // OBS-16 as amended (spec ledger) and SD-70 as written: a scheme-relative value is read as the https URL it denotes and
    // written back without the scheme; a parseable absolute value is redacted like a request URL; any other value with an
    // authority (an absolute one whose scheme URL does not know) has that authority's userinfo, up to its last '@',
    // masked; a relative/unparseable value keeps its path and gets "?***" when it carried a query or a fragment.
    // Optional fix under test (-Dws=true): a ws/wss value is read as the http/https URL OkHttp reads it as.
    static final boolean WS_AS_HTTP = Boolean.getBoolean("ws");
    static String modelValue(String v) {
        String as = v;
        String lower = v.toLowerCase(Locale.ROOT);
        boolean schemeRelative = false;
        if (!plant.equals("valueAsWritten")) {
            if (v.startsWith("//") && !plant.equals("valueAbsoluteOnly")) { as = "https:" + v; schemeRelative = true; }
            else if (WS_AS_HTTP && lower.startsWith("wss:")) as = "https:" + v.substring(4);
            else if (WS_AS_HTTP && lower.startsWith("ws:")) as = "http:" + v.substring(3);
        }
        try {
            URL u = new URL(as);
            String s = u.getProtocol().toLowerCase(Locale.ROOT);
            if (s.equals("http") || s.equals("https")) {
                String r = model(u);
                return schemeRelative && r.startsWith("https:") ? r.substring("https:".length()) : r;
            }
        } catch (Exception ignored) { }
        // otherwise: an authority after "//" (RFC 3986 delimiters) has its userinfo masked; path kept; ?*** marker
        int q = indexOfAny(v, "?#");
        String head = q < 0 ? v : v.substring(0, q);
        int ss = head.indexOf("//");
        if (ss >= 0 && head.substring(0, ss).matches("([A-Za-z][A-Za-z0-9+.-]*:)?") && !(plant.equals("valueAbsoluteOnly") && ss == 0)) {
            int end = indexOfAny(head.substring(ss + 2), "/");
            String auth = end < 0 ? head.substring(ss + 2) : head.substring(ss + 2, ss + 2 + end);
            int at = auth.lastIndexOf('@');
            if (at >= 0) head = head.substring(0, ss + 2) + "***:***@" + head.substring(ss + 2 + at + 1);
        }
        return q < 0 ? head : head + "?***";
    }
    static int indexOfAny(String s, String chars) {
        for (int i = 0; i < s.length(); i++) if (chars.indexOf(s.charAt(i)) >= 0) return i;
        return -1;
    }

    // ---------- SD-59's shared resolver as written ----------
    static final java.util.regex.Pattern SCHEME = java.util.regex.Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:");
    /** absoluteAsWritten: an absolute reference is URL(ref); otherwise URL(base, ref) for it too (Java's non-strict rule). */
    static URL sd59(URL base, String ref, boolean absoluteAsWritten) throws Exception {
        if (absoluteAsWritten && SCHEME.matcher(ref).find()) return new URL(ref);
        if (ref.startsWith("?")) return new URL(base.getProtocol() + "://" + base.getAuthority() + base.getPath() + ref);
        URL u = new URL(base, ref);
        if (ref.startsWith("/") && !ref.startsWith("//")) {
            String path = removeDots(u.getPath());
            String tail = (u.getQuery() != null ? "?" + u.getQuery() : "") + (u.getRef() != null ? "#" + u.getRef() : "");
            return new URL(u.getProtocol() + "://" + u.getAuthority() + path + tail);
        }
        return u;
    }
    /** RFC 3986 section 5.2.4. */
    static String removeDots(String in) {
        StringBuilder out = new StringBuilder();
        while (!in.isEmpty()) {
            if (in.startsWith("../")) in = in.substring(3);
            else if (in.startsWith("./")) in = in.substring(2);
            else if (in.startsWith("/./")) in = in.substring(2);
            else if (in.equals("/.")) in = "/";
            else if (in.startsWith("/../")) { in = in.substring(3); int k = out.lastIndexOf("/"); out.setLength(Math.max(k, 0)); }
            else if (in.equals("/..")) { in = "/"; int k = out.lastIndexOf("/"); out.setLength(Math.max(k, 0)); }
            else if (in.equals(".") || in.equals("..")) in = "";
            else { int start = in.startsWith("/") ? 1 : 0; int n = in.indexOf('/', start); if (n < 0) n = in.length(); out.append(in, 0, n); in = in.substring(n); }
        }
        return out.toString();
    }

    // ---------- rows ----------
    static List<String> spellings(URL root) {
        String s = root.getProtocol();
        String h = root.getHost();
        String a = root.getAuthority();
        String hp = a.substring(a.lastIndexOf('@') + 1);
        int def = s.equals("https") ? 443 : 80, other = s.equals("https") ? 80 : 443;
        List<String> r = new ArrayList<>();
        String classes = "-._~aZ9!$&'()*+,;=:@";
        // grammar: each authority character in userinfo, host and port positions; a pct-encoded triplet
        for (char c : classes.toCharArray()) {
            r.add("G|" + s + "://u" + c + "v:" + SECRET + "@" + hp + "/p");
            if (!h.startsWith("[")) r.add("G|" + s + "://" + h.charAt(0) + c + h.substring(1) + "/p");
            r.add("G|" + s + "://" + h + (h.startsWith("[") ? "" : "") + ":" + def + c + "/p");
        }
        r.add("G|" + s + "://u%41v:" + SECRET + "@" + hp + "/p");
        r.add("G|" + s + "://" + (h.startsWith("[") ? h : h.charAt(0) + "%41" + h.substring(1)) + "/p");
        for (String host : new String[] {"127.0.0.1", "[::1]", "[0:0:0:0:0:0:0:1]", "[fe80::1%25eth0]:8443", "[fe80::1%25eth1]:8443", "[FE80::1%25eth0]:8443", "[fe80::1%eth0]:8443", "[v1.x]", "", ":" + def})
            r.add("G|" + s + "://" + host + "/p");
        for (String port : new String[] {"", ":", ":" + def, ":" + other, ":0" + def, ":+" + def, ":8443", ":65979"})
            r.add("G|" + s + "://" + h + port + "/p");
        // hostile classes
        for (String c : new String[] {"\\", " ", "\t", "\"", "<", ">", "^", "`", "{", "|", "}", "é"}) {
            r.add("H|" + s + "://u" + c + ":" + SECRET + "@" + hp + "/p");
            r.add("H|" + s + "://evil.example" + c + "@" + hp + "/p");
            r.add("H|" + s + "://" + hp + c + "@evil.example/p");
            r.add("H|" + s + "://" + h + c + "evil.example/p");
            r.add("H|" + s + "://" + h + ":" + def + c + "/p");
            r.add("H|" + s + "://" + h + ":" + def + c + "@evil.example/p");
        }
        String[][] look = {{"i", "ı"}, {"i", "İ"}, {"s", "ſ"}, {"k", "K"}, {"ss", "ß"}};
        for (String[] l : look) if (!h.startsWith("[") && h.contains(l[0])) r.add("H|" + s + "://" + h.replace(l[0], l[1]) + "/p");
        r.add("H|" + s.toUpperCase(Locale.ROOT) + "://" + hp.toUpperCase(Locale.ROOT) + "/p");
        r.add("H|" + s + "://evil.example%40" + hp + "/p");
        r.add("H|" + s + "://u%40v:" + SECRET + "@" + hp + "/p");
        r.add("H|" + s + "://a@b:" + SECRET + "@" + hp + "/p");
        r.add("H|" + s + "://bob@evil.example:" + SECRET + "@" + hp + "/p");
        r.add("H|" + s + "://" + hp + "@@evil.example/p");
        r.add("H|" + s + ":" + hp + "/p");
        r.add("H|" + s + ":/u:" + SECRET + "@" + hp + "/p");
        r.add("H|" + s + ":///u:" + SECRET + "@" + hp + "/p");
        r.add("H|" + s + ":u:" + SECRET + "@" + hp + "/p");
        r.add("H|" + s + ":\\\\evil.example\\@" + hp + "/p");
        r.add("H|" + "//evil.example\\@" + hp + "/p");
        r.add("H|" + s + "://" + h + "./p");
        r.add("H|" + s + "://" + h + "../p");
        r.add("H|" + s + "://evil.example?@" + hp + "/p");
        r.add("H|" + s + "://evil.example#@" + hp + "/p");
        List<String> extra = new ArrayList<>();
        for (String t : r) { String sp = t.substring(2); int k = sp.indexOf("://"); if (k > 0) extra.add("N|" + sp.substring(k + 1)); }
        for (String rel : new String[] {"?page=2", "/v1/../v2", "/..//evil.example/p", "/.//evil.example/p", "..//evil.example/p", "./..//evil.example/p",
                "/%2e%2e//evil.example/p", "/..\\evil.example/p", "\\evil.example/p", "/\\evil.example/p", "\\/evil.example/p", "?@evil.example", "#@evil.example",
                "/v1/..;/evil.example", "", ".", "..", "/", "//", "///evil.example/p", "////evil.example/p"})
            extra.add("R|" + rel);
        r.addAll(extra);
        return r;
    }

    public static void main(String[] args) throws Exception {
        String[] roots = {"https://api.example/v1/items?page=1", "http://api.example/", "https://api.example:8443/",
            "https://[::1]/", "https://[fe80::1%25eth0]:8443/", "https://user@api.example/", "https://strasse.kiosk.example/"};
        String[] plants = args.length > 0 ? args : new String[] {"none", "noScan", "ignoreCase", "idn", "noScan+ignoreCase", "noScan+idn", "anyAt", "userInfoField", "redactorUserInfoField",
            "redactorNoAuthorityVerbatim", "redactorEmptyHostSentinel", "valueAbsoluteOnly", "valueAsWritten", "semicolon"};
        System.out.println("ws-as-http=" + WS_AS_HTTP);
        System.out.println("java " + System.getProperty("java.version"));
        for (String p : plants) {
            plant = p;
            int[] sdRows = new int[4]; int rows = 0, uriRouteRows = 0, multiAtHost = 0, urlRefused = 0, trusted = 0, aRed = 0, bRed = 0, cRed = 0, eRed = 0, valueRed = 0;
            Map<String, Integer> classes = new TreeMap<>();
            for (String rs : roots) {
                URL root = new URL(rs);
                String ro = origin(root);
                String rok = ok(root.toExternalForm()), ruri = uri(root.toExternalForm());
                for (String tagged : spellings(root)) {
                    String cls = tagged.substring(0, 1);
                    String sp = tagged.substring(2);
                    rows++;
                    // raw value redaction (always)
                    for (String v : new String[] {sp + SUFFIX, sp.replaceFirst("^[a-zA-Z]+:", "") + SUFFIX, sp.replaceFirst("^[a-zA-Z]+:", "wss:") + SUFFIX}) {
                        String out = modelValue(v);
                        if (leaks(out, v, root)) { valueRed++; bump(classes, "value " + show(v)); }
                    }
                  for (int route = 0; route < Integer.getInteger("routes", 4); route++) {
                    URL x;
                    if (route == 0) { try { x = new URL(root, sp + SUFFIX); } catch (Exception e) { urlRefused++; continue; } }
                    else if (route == 1) { try { x = new URI(root.toExternalForm()).resolve(sp + SUFFIX).toURL(); uriRouteRows++; } catch (Throwable e) { continue; } }
                    else { try { x = sd59(root, sp + SUFFIX, route == 2); sdRows[route]++; } catch (Throwable e) { continue; } }
                    String rt = route == 0 ? "" : route == 1 ? "[URI.resolve] " : route == 2 ? "[SD59 abs-as-written] " : "[SD59 URL(base,ref)] ";
                    // the empty-host clause stands in for an '@' count: count authorities with two '@' and a non-empty host
                    if (x.getAuthority() != null && x.getAuthority().indexOf('@') != x.getAuthority().lastIndexOf('@') && x.getHost() != null && !x.getHost().isEmpty()) { multiAtHost++; bump(classes, "MULTI@ " + rt + show(sp)); }
                    String xs = x.toExternalForm();
                    String xo = origin(x);
                    // (a)
                    if (ro != null && ro.equals(xo)) {
                        trusted++;
                        String xok = ok(xs), xuri = uri(xs);
                        if ((!xok.equals("REFUSED") && !xok.equals(rok)) || (!xuri.equals("REFUSED") && !xuri.equals(ruri))) {
                            aRed++; bump(classes, "a " + rt + rs + " <- " + show(sp) + " ok=" + xok + " uri=" + xuri);
                        }
                    }
                    // (b) strip leaves nothing an oracle reads as userinfo (URLs with an authority)
                    if (x.getAuthority() != null && !x.getAuthority().isEmpty()) {
                        String st = strip(x).toExternalForm();
                        String ou = okUser(st), uu = uriUser(st);
                        if ((!ou.isEmpty() && !ou.equals(":")) || uu != null) { bRed++; bump(classes, "b " + rt + show(sp) + " ok=" + ou + " uri=" + uu); }
                    }
                    // (c) no secret survives the model
                    String red = model(x);
                    if (leaks(red, xs, null)) { cRed++; bump(classes, "c " + rt + show(sp) + " -> " + show(red)); }
                    // (e) redacted text names the host OkHttp reads from the stripped URL
                    boolean hasAuth = x.getAuthority() != null && !x.getAuthority().isEmpty();
                    if (hasAuth && !ok(xs).equals("REFUSED")) {
                        String want = ok(strip(x).toExternalForm()), got = red.equals(SENTINEL) ? "SENTINEL" : ok(red);
                        if (!want.equals(got)) { eRed++; bump(classes, "e " + rt + show(sp) + " want=" + want + " got=" + got + " red=" + show(red)); }
                    }
                  }
                }
            }
            System.out.printf("plant=%-28s sd59Rows=" + sdRows[2] + "/" + sdRows[3] + " rows=%d uriRouteRows=%d urlRefused=%d trustedRows=%d multiAtHost=%d  a=%d b=%d c=%d d=%d value=%d%n", p, rows, uriRouteRows, urlRefused, trusted, multiAtHost, aRed, bRed, cRed, eRed, valueRed);
            int shown = 0;
            for (Map.Entry<String, Integer> e : classes.entrySet()) { if (shown++ < LIMIT) System.out.println("     " + e.getKey()); }
            if (classes.size() > LIMIT) System.out.println("     ... " + (classes.size() - LIMIT) + " more");
        }
        // a204323's real UrlRedactor over the same redaction rows
        plant = "none";
        int baseRed = 0, baseValueRed = 0, n = 0;
        Map<String, Integer> baseClasses = new TreeMap<>();
        for (String rs : roots) {
            URL root = new URL(rs);
            for (String tagged : spellings(root)) {
                String sp = tagged.substring(2);
                for (String v : new String[] {sp + SUFFIX, sp.replaceFirst("^[a-zA-Z]+:", "") + SUFFIX, sp.replaceFirst("^[a-zA-Z]+:", "wss:") + SUFFIX}) {
                    String out;
                    try { out = UrlRedactor.redactUrlValue(v); } catch (Throwable t) { out = "THREW " + t; }
                    if (leaks(out, v, root)) { baseValueRed++; bump(baseClasses, "value " + show(v.length() > 70 ? v.substring(0, 70) : v)); }
                }
                URL x;
                try { x = new URL(root, sp + SUFFIX); } catch (Exception e) { continue; }
                n++;
                String out;
                try { out = UrlRedactor.redact(x); } catch (Throwable t) { out = "THREW " + t; }
                if (leaks(out, x.toExternalForm(), null)) { baseRed++; bump(baseClasses, "redact " + show(sp)); }
            }
        }
        System.out.println("a204323 UrlRedactor: redact rows=" + n + " leaking=" + baseRed + "; redactUrlValue leaking=" + baseValueRed);
        int shown = 0;
        for (String k : baseClasses.keySet()) { if (shown++ < 25) System.out.println("     " + k); }
        System.exit(0);
    }

    static void bump(Map<String, Integer> m, String k) { Integer v = m.get(k); m.put(k, v == null ? 1 : v + 1); }
    static String show(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) { if (c < 0x20 || c > 0x7e) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
        return b.toString();
    }
}
