import java.net.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * SD-59 as written at d32af9c: the shared resolver (URL(base, ref); RFC 3986 section 5.2.2 where URL follows RFC 2396:
 * an empty-path, authority-less reference keeps the base path, any other relative one has its resolved path's dot
 * segments removed; an absolute one used as written) and the callers' refusal (URI rejects the resolved text with
 * userinfo still in it, or URL.host empty once userinfo is removed). Each spelling of Corpus6 plus RFC 3986 section
 * 5.4's examples and the assignment's malformed spellings goes through Redirect's and the paginator's caller logic; each
 * followed hop is judged by SD-40's origin (Corpus6.origin) and compared with what OkHttp (Request.Builder.url(String))
 * and the JDK transport (URI, host required) would connect to.
 */
public class Corpus7 {
    static final Pattern SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:");
    static String mode = "asWritten"; // rebuild mode for the dot-segment rule: asWritten (recompose, RFC 3986 5.3) or naive (URL(u, path))

    static String trimCtl(String s) {
        int a = 0, b = s.length();
        while (b > 0 && s.charAt(b - 1) <= ' ') b--;
        while (a < b && s.charAt(a) <= ' ') a++;
        return s.substring(a, b);
    }

    /** The shared function. absAsWritten: an absolute reference is URL(ref); else URL(base, ref) for it too. */
    static URL resolve(URL base, String ref, boolean absAsWritten) throws Exception {
        String r = trimCtl(ref);
        if (SCHEME.matcher(r).find()) return absAsWritten ? new URL(ref) : new URL(base, ref);
        if (Boolean.getBoolean("fix4") && r.startsWith("////")) return new URL(base.getProtocol() + ":" + r);
        URL u = new URL(base, ref);
        int hash = r.indexOf('#');
        String beforeFrag = hash < 0 ? r : r.substring(0, hash);
        int q = beforeFrag.indexOf('?');
        String pathPart = q < 0 ? beforeFrag : beforeFrag.substring(0, q);
        boolean hasAuthority = r.startsWith("//");
        String path, query;
        if (!hasAuthority && pathPart.isEmpty()) {
            path = base.getPath();
            query = q >= 0 ? beforeFrag.substring(q + 1) : base.getQuery();
        } else {
            path = Corpus6.removeDots(u.getPath());
            query = u.getQuery();
        }
        String frag = u.getRef();
        String tail = (query != null ? "?" + query : "") + (frag != null ? "#" + frag : "");
        if (mode.equals("naive")) return new URL(u, path + tail);
        String auth = u.getAuthority();
        return new URL(u.getProtocol() + ":" + (auth != null ? "//" + auth : "") + path + tail);
    }

    static boolean uriRejects(String s) { try { new URI(s); return false; } catch (URISyntaxException e) { return true; } }

    /** OkHttp transport's view: Request.Builder().url(toExternalForm()). */
    static String okConn(String s) {
        try { okhttp3.HttpUrl h = new okhttp3.Request.Builder().url(s).build().url(); return h.scheme() + "|" + h.host() + "|" + h.port(); }
        catch (Exception e) { return "REFUSED"; }
    }
    static String okUser(String s) {
        try { okhttp3.HttpUrl h = new okhttp3.Request.Builder().url(s).build().url(); return h.username() + ":" + h.password(); }
        catch (Exception e) { return ":"; }
    }
    /** JDK transport's view (SD-29): URI, refused when it reads no host. */
    static String jdkConn(String s) { return Corpus6.uri(s); }

    /** Returns a verdict; for a followed hop, "F|trusted|sent". */
    static String caller(URL root, String ref, boolean abs, boolean paginator) {
        URL x;
        try { x = resolve(root, ref, abs); } catch (Throwable e) { return "U-URL"; }
        String xs = x.toExternalForm();
        if (uriRejects(xs)) return "U-URI";
        String sch = x.getProtocol().toLowerCase(Locale.ROOT);
        if (!sch.equals("http") && !sch.equals("https")) return "N-SCHEME";
        URL stripped;
        try { stripped = Corpus6.strip(x); } catch (Throwable e) { return "U-STRIP " + e; }
        if (stripped.getHost() == null || stripped.getHost().isEmpty()) return "U-EMPTYHOST";
        String ro = Corpus6.origin(root);
        URL sent;
        if (paginator) sent = ro != null && ro.equals(Corpus6.origin(x)) ? x : stripped;
        else sent = stripped;
        boolean trusted = ro != null && ro.equals(Corpus6.origin(sent));
        return "F|" + trusted + "|" + sent.toExternalForm();
    }

    public static void main(String[] args) throws Exception {
        Corpus6.plant = System.getProperty("plant", "none");
        mode = System.getProperty("mode", "asWritten");
        System.out.println("plant=" + Corpus6.plant);
        System.out.println("java " + System.getProperty("java.version") + " mode=" + mode);
        String[] roots = {"https://api.example/v1/items?page=1", "http://api.example/", "https://api.example:8443/",
            "https://[::1]/", "https://[fe80::1%25eth0]:8443/", "https://user@api.example/", "https://strasse.kiosk.example/",
            "http://a/b/c/d;p?q"};
        List<String> extraRel = Arrays.asList("::not a url::", "/a b", "\\", "//", "///h/p", " //evil.example/p", "\t//evil.example/p",
            "//evil.example/../p", "//evil.example/./p", "/..//evil.example", "..//..//evil.example", "/.//evil.example",
            "/./..//evil.example/p", "./../..//evil.example", "//api.example/..//evil.example/p", "%2F%2Fevil.example/p",
            "/%2e%2e//evil.example", "/..%2F/evil.example", "//@evil.example", "//api.example@evil.example/p", "//evil.example%40api.example/p",
            "?@evil.example", "#//evil.example", "?//evil.example", "//?x", "//#x", "///", "////", "/\\evil.example", "\\\\evil.example/p",
            "////h/p", "/////h/p", "https:////h/p", "https:", "https:?x", "https:#x", "https://", "http:g", "https:g", "HTTPS://API.EXAMPLE/p", "//API.EXAMPLE/p");
        String[] rfc = {"g:h", "g", "./g", "g/", "/g", "//g", "?y", "g?y", "#s", "g#s", "g?y#s", ";x", "g;x", "g;x?y#s", "", ".", "./", "..",
            "../", "../g", "../..", "../../", "../../g", "../../../g", "../../../../g", "/./g", "/../g", "g.", ".g", "g..", "..g", "./../g",
            "./g/.", "g/./h", "g/../h", "g;x=1/./y", "g;x=1/../y", "g?y/./x", "g?y/../x", "g#s/./x", "g#s/../x", "http:g"};
        String[] want = {"g:h", "http://a/b/c/g", "http://a/b/c/g", "http://a/b/c/g/", "http://a/g", "http://g", "http://a/b/c/d;p?y",
            "http://a/b/c/g?y", "http://a/b/c/d;p?q#s", "http://a/b/c/g#s", "http://a/b/c/g?y#s", "http://a/b/c/;x", "http://a/b/c/g;x",
            "http://a/b/c/g;x?y#s", "http://a/b/c/d;p?q", "http://a/b/c/", "http://a/b/c/", "http://a/b/", "http://a/b/", "http://a/b/g",
            "http://a/", "http://a/", "http://a/g", "http://a/g", "http://a/g", "http://a/g", "http://a/g", "http://a/b/c/g.",
            "http://a/b/c/.g", "http://a/b/c/g..", "http://a/b/c/..g", "http://a/b/g", "http://a/b/c/g/", "http://a/b/c/g/h",
            "http://a/b/c/h", "http://a/b/c/g;x=1/y", "http://a/b/c/y", "http://a/b/c/g?y/./x", "http://a/b/c/g?y/../x",
            "http://a/b/c/g#s/./x", "http://a/b/c/g#s/../x", "http:g"};

        // 1. RFC 3986 section 5.4 through the function (both absolute readings) and through URL(base, ref)
        URL rb = new URL("http://a/b/c/d;p?q");
        int fnMiss = 0, urlMiss = 0;
        StringBuilder misses = new StringBuilder();
        for (int i = 0; i < rfc.length; i++) {
            String got, gotUrl;
            try { got = resolve(rb, rfc[i], true).toExternalForm(); } catch (Throwable e) { got = "ERR " + e; }
            try { gotUrl = new URL(rb, rfc[i]).toExternalForm(); } catch (Throwable e) { gotUrl = "ERR " + e; }
            if (!got.equals(want[i])) { fnMiss++; misses.append("   fn   ").append(rfc[i]).append(" -> ").append(got).append(" want ").append(want[i]).append('\n'); }
            if (!gotUrl.equals(want[i])) { urlMiss++; misses.append("   URL  ").append(rfc[i]).append(" -> ").append(gotUrl).append(" want ").append(want[i]).append('\n'); }
        }
        System.out.println("RFC 3986 5.4: " + rfc.length + " examples; function misses " + fnMiss + "; URL(base, ref) misses " + urlMiss);
        System.out.print(misses);
        for (String r : rfc) {
            System.out.printf("   5.4 %-14s redirect(abs)=%s | redirect(URL(b,r))=%s%n", "[" + r + "]", caller(rb, r, true, false), caller(rb, r, false, false));
        }

        // 2. the malformed spellings and the extras, against the first root, shown in full
        URL r0 = new URL(roots[0]);
        for (String r : extraRel) {
            String raw;
            try { URL u = resolve(r0, r, true); raw = u.toExternalForm() + " URL.host='" + u.getHost() + "' ok=" + okConn(u.toExternalForm()) + " jdk=" + jdkConn(u.toExternalForm()); }
            catch (Throwable e) { raw = "ERR " + e.getClass().getSimpleName(); }
            System.out.printf("   X %-36s fn=%s%n     %-36s redirect=%s paginator=%s%n", "[" + Corpus6.show(r) + "]", Corpus6.show(raw), "", caller(r0, r, true, false), caller(r0, r, true, true));
        }

        // 3. the whole corpus: Corpus6's spellings (G, H, N, R rows) plus extras, every root, both absolute readings, both callers
        int rows = 0, followed = 0, trustedRows = 0, aRed = 0, userRed = 0;
        Map<String, Integer> verdicts = new TreeMap<>();
        Map<String, Integer> bad = new TreeMap<>();
        for (String rs : roots) {
            URL root = new URL(rs);
            String ro = Corpus6.origin(root);
            String rok = okConn(root.toExternalForm()), rjdk = jdkConn(root.toExternalForm());
            List<String> sps = new ArrayList<>();
            for (String t : Corpus6.spellings(root)) sps.add(t.substring(2));
            sps.addAll(extraRel);
            sps.addAll(Arrays.asList(rfc));
            for (String sp : sps) {
                for (String suffix : new String[] {"", Corpus6.SUFFIX}) {
                    for (int abs = 0; abs < 2; abs++) {
                        for (int pg = 0; pg < 2; pg++) {
                            rows++;
                            String v = caller(root, sp + suffix, abs == 0, pg == 1);
                            String key = v.startsWith("F|") ? "F-" + (v.startsWith("F|true") ? "trusted" : "untrusted") : v;
                            Corpus6.bump(verdicts, key);
                            if (!v.startsWith("F|")) continue;
                            followed++;
                            boolean trusted = v.startsWith("F|true");
                            String sent = v.substring(v.indexOf('|', 2) + 1);
                            String ok = okConn(sent), jdk = jdkConn(sent);
                            if (trusted) {
                                trustedRows++;
                                if ((!ok.equals("REFUSED") && !ok.equals(rok)) || (!jdk.equals("REFUSED") && !jdk.equals(rjdk))) {
                                    aRed++; Corpus6.bump(bad, "a " + (pg == 1 ? "pag " : "red ") + rs + " <- " + Corpus6.show(sp) + " sent=" + Corpus6.show(sent) + " ok=" + ok + " jdk=" + jdk);
                                }
                            }
                            // an untrusted hop, or any Redirect hop, carries no userinfo either transport reads
                            if (!trusted || pg == 0) {
                                String ou = okUser(sent), uu = Corpus6.uriUser(sent);
                                if (!ou.equals(":") || uu != null) { userRed++; Corpus6.bump(bad, "user " + (pg == 1 ? "pag " : "red ") + Corpus6.show(sp) + " sent=" + Corpus6.show(sent) + " ok=" + ou + " uri=" + uu); }
                            }
                        }
                    }
                }
            }
        }
        System.out.println("corpus rows=" + rows + " followed=" + followed + " trusted=" + trustedRows + " a(trusted but a transport connects elsewhere)=" + aRed + " userinfo-on-wire=" + userRed);
        System.out.println("verdicts " + verdicts);
        int shown = 0;
        for (String k : bad.keySet()) if (shown++ < 30) System.out.println("     " + k);
        System.exit(0);
    }
}
