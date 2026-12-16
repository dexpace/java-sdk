import java.net.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * SD-59 as written at 4ade8be: the shared resolver (URL(base, ref); by RFC 3986 section 5.2.2 where the two differ: an
 * authority-less reference with an empty path keeps the base path; one starting with "////" keeps the empty authority;
 * any other relative one has its resolved path's dot segments removed, recomposed per RFC 3986 section 5.3; an absolute
 * one used as written) and the callers' refusal: (1) URI rejects the resolved text, userinfo still in it; (2) URL(base,
 * ref) refuses it; (3) once userinfo is removed (SD-41's reading), URI reads no host, or a port outside 1-65535.
 * Redirect always strips userinfo (REDIR-12); the paginator strips when the resolved URL's origin differs or has none
 * (SD-44). Each followed hop is judged by SD-40 (Corpus6n.origin) and compared with OkHttp (Request.Builder.url of
 * toExternalForm, as RequestAdapter does) and the JDK transport (URL.toURI, host required, port 1-65535). Logs: the raw
 * Location value through SD-70's redactUrlValue model; a followed hop's URL through the redact model.
 *
 * -Dtrim=true: test "starts with ////" and "no authority, empty path" after URL's own whitespace trim.
 * -Dcheck=sent: clause (3) on the URL the caller sends (the paginator keeps a same-origin link's userinfo) instead of the
 *   stripped one.
 * -Dplant=dropNoHost|urlHostEmpty|dropPort|dropUriReject|dropFourSlash: drop or weaken one clause, to see the corpus
 *   react.
 */
public class Corpus8 {
    static final Pattern SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:");
    static final boolean TRIM = Boolean.getBoolean("trim");
    static final String CHECK = System.getProperty("check", "stripped");
    static String rule = System.getProperty("plant", "none");

    static String trimCtl(String s) {
        int a = 0, b = s.length();
        while (b > 0 && s.charAt(b - 1) <= ' ') b--;
        while (a < b && s.charAt(a) <= ' ') a++;
        return s.substring(a, b);
    }

    static String[] splitPQF(String s) {
        int hash = s.indexOf('#');
        String frag = hash < 0 ? null : s.substring(hash + 1);
        String before = hash < 0 ? s : s.substring(0, hash);
        int q = before.indexOf('?');
        String query = q < 0 ? null : before.substring(q + 1);
        String path = q < 0 ? before : before.substring(0, q);
        return new String[] {path, query, frag};
    }

    /** The shared function as SD-59 states it. */
    static URL resolve(URL base, String ref, boolean absAsWritten) throws Exception {
        String r = TRIM ? trimCtl(ref) : ref;
        if (SCHEME.matcher(r).find()) return absAsWritten ? new URL(ref) : new URL(base, ref);
        if (r.startsWith("////") && !rule.equals("dropFourSlash")) {
            String[] pqf = splitPQF(r.substring(2));
            String path = Corpus6n.removeDots(pqf[0]);
            return new URL(base.getProtocol() + "://" + path + (pqf[1] != null ? "?" + pqf[1] : "") + (pqf[2] != null ? "#" + pqf[2] : ""));
        }
        URL u = new URL(base, ref);
        String[] pqf = splitPQF(r);
        boolean hasAuthority = r.startsWith("//");
        String path, query;
        if (!hasAuthority && pqf[0].isEmpty()) {
            path = base.getPath();
            query = pqf[1] != null ? pqf[1] : base.getQuery();
        } else {
            path = Corpus6n.removeDots(u.getPath());
            query = u.getQuery();
        }
        String frag = u.getRef();
        String tail = (query != null ? "?" + query : "") + (frag != null ? "#" + frag : "");
        String auth = u.getAuthority();
        return new URL(u.getProtocol() + ":" + (auth != null ? "//" + auth : "") + path + tail);
    }

    static boolean uriRejects(String s) { try { new URI(s); return false; } catch (URISyntaxException e) { return true; } }

    /** OkHttp transport's view (RequestAdapter: Request.Builder().url(toExternalForm())). */
    static String okConn(String s) {
        try { okhttp3.HttpUrl h = new okhttp3.Request.Builder().url(s).build().url(); return h.scheme() + "|" + h.host() + "|" + h.port(); }
        catch (Exception e) { return "REFUSED"; }
    }
    static String okWhy(String s) {
        try { new okhttp3.Request.Builder().url(s).build(); return "ok"; } catch (Exception e) { return String.valueOf(e.getMessage()); }
    }
    static String okUser(String s) {
        try { okhttp3.HttpUrl h = new okhttp3.Request.Builder().url(s).build().url(); return h.username() + ":" + h.password(); }
        catch (Exception e) { return ":"; }
    }
    /** JDK transport's view: URL.toURI(), scheme http(s), host required, port 1-65535 (InetSocketAddress). */
    static String jdkConn(String s) {
        try {
            URI x = new URI(s);
            if (x.getHost() == null) return "REFUSED-NOHOST";
            String sch = x.getScheme().toLowerCase(Locale.ROOT);
            if (!sch.equals("http") && !sch.equals("https")) return "REFUSED-SCHEME";
            int p = x.getPort() != -1 ? x.getPort() : (sch.equals("https") ? 443 : 80);
            if (p < 0 || p > 65535) return "REFUSED-PORT";
            return sch + "|" + x.getHost().toLowerCase(Locale.ROOT) + "|" + p;
        } catch (Exception e) { return "REFUSED-URI"; }
    }

    /** A verdict; for a followed hop, "F|trusted|sent". */
    static String caller(URL root, String ref, boolean abs, boolean paginator) {
        URL x;
        try { x = resolve(root, ref, abs); } catch (Throwable e) { return "U-URL"; }
        try { new URL(root, ref); } catch (Throwable e) { return "U-URL(base,ref)"; }
        String xs = x.toExternalForm();
        if (!rule.equals("dropUriReject") && uriRejects(xs)) return "U-URI";
        String sch = x.getProtocol().toLowerCase(Locale.ROOT);
        if (!sch.equals("http") && !sch.equals("https")) return "N-SCHEME";
        URL stripped;
        try { stripped = Corpus6n.strip(x); } catch (Throwable e) { return "U-STRIP " + e; }
        String ro = Corpus6n.origin(root);
        URL sent;
        if (paginator) sent = ro != null && ro.equals(Corpus6n.origin(x)) ? x : stripped;
        else sent = stripped;
        URL checked = CHECK.equals("sent") ? sent : stripped;
        if (rule.equals("cap")) {
            // the transport-capability rule: URL.host empty or URL.port outside 1-65535, then the transport's canSend
            if (checked.getHost() == null || checked.getHost().isEmpty()) return "U-NOHOST";
            if (checked.getPort() != -1 && (checked.getPort() < 1 || checked.getPort() > 65535)) return "U-PORT";
            String t = System.getProperty("transport", "none");
            if (t.equals("ok") && okConn(sent.toExternalForm()).equals("REFUSED")) return "U-CANSEND";
            if (t.equals("jdk") && jdkConn(sent.toExternalForm()).startsWith("REFUSED")) return "U-CANSEND";
        } else if (rule.equals("urlHostEmpty")) {
            if (checked.getHost() == null || checked.getHost().isEmpty()) return "U-NOHOST";
        } else if (!rule.equals("dropNoHost")) {
            URI su;
            try { su = new URI(checked.toExternalForm()); } catch (URISyntaxException e) { return "U-URI-STRIPPED"; }
            if (su.getHost() == null) return "U-NOHOST";
            if (!rule.equals("dropPort") && su.getPort() != -1 && (su.getPort() < 1 || su.getPort() > 65535)) return "U-PORT";
        } else {
            URI su;
            try { su = new URI(checked.toExternalForm()); } catch (URISyntaxException e) { return "U-URI-STRIPPED"; }
            if (su.getPort() != -1 && (su.getPort() < 1 || su.getPort() > 65535)) return "U-PORT";
        }
        boolean trusted = ro != null && ro.equals(Corpus6n.origin(sent));
        return "F|" + trusted + "|" + sent.toExternalForm();
    }

    static String why(String ok) { return ok; }

    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version") + " trim=" + TRIM + " check=" + CHECK + " plant=" + rule);
        String[] roots = {"https://api.example/v1/items?page=1", "http://api.example/", "https://api.example:8443/",
            "https://[::1]/", "https://[fe80::1%25eth0]:8443/", "https://user@api.example/", "https://strasse.kiosk.example/",
            "http://a/b/c/d;p?q", "https://ibm.example/"};
        List<String> extraRel = Arrays.asList("::not a url::", "/a b", "\\", "//", "///h/p", " //evil.example/p", "\t//evil.example/p",
            "//evil.example/../p", "//evil.example/./p", "/..//evil.example", "..//..//evil.example", "/.//evil.example",
            "/./..//evil.example/p", "./../..//evil.example", "//api.example/..//evil.example/p", "%2F%2Fevil.example/p",
            "/%2e%2e//evil.example", "/..%2F/evil.example", "//@evil.example", "//api.example@evil.example/p", "//evil.example%40api.example/p",
            "?@evil.example", "#//evil.example", "?//evil.example", "//?x", "//#x", "///", "////", "/\\evil.example", "\\\\evil.example/p",
            "////h/p", "/////h/p", " ////h/p", "\t////h/p", "////h/../p", "https:////h/p", "https:///h/p", "https:", "https:?x", "https:#x",
            "https://", "http:g", "https:g", "HTTPS://API.EXAMPLE/p", "//API.EXAMPLE/p",
            // round 7's new classes: no host URI reads, ports out of range, URL-refused ports
            "http://my_host/p2", "//my_host/p2", "http://ıbm.example/p2", "//ıbm.example/p2", "http://ex%61mple.com/p2", "//ex%61mple.com/p2",
            "http://api.example:65536/p2", "//api.example:65536/p2", "http://api.example:0/p2", "//api.example:0/p2",
            "http://api.example:99999999999/p2", "http://h:x/p", "//h:x/p", "https://B\\@A/", "//B\\@A/",
            "http://-a.example/p", "http://a-.example/p", "http://a..example/p", "http://1.2.3/p", "http://127.1/p", "http://0x7f.0.0.1/p",
            "http://2130706433/p", "http://[fe80::1%25eth0]:8443/p", "http://[fe80::1%eth0]/p", "http://[v1.x]/p",
            "http://" + repeat('a', 64) + ".example/p", "http://" + repeat('a', 63) + ".example/p", "http://a.example.:8443/p",
            "http://api.example:+443/p", "http://api.example:0443/p", "http://api.example:/p", "http://u:p@my_host/p2",
            "http://my_host@api.example/p", "http://a@b@api.example/p", "https://api.example@my_host/p",
            "http://API.example/p?page[number]=2", "/péth", "http://ué@api.example/p", "http://api.example/pé",
            "//api.example:443/p", "//api.example:8443/p", "https://api.example:8443/p", "http://xn--bm-gpa.example/p");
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

        URL rb = new URL("http://a/b/c/d;p?q");
        int fnMiss = 0;
        StringBuilder misses = new StringBuilder();
        for (int i = 0; i < rfc.length; i++) {
            String got;
            try { got = resolve(rb, rfc[i], true).toExternalForm(); } catch (Throwable e) { got = "ERR " + e; }
            if (!got.equals(want[i])) { fnMiss++; misses.append("   fn ").append(rfc[i]).append(" -> ").append(got).append(" want ").append(want[i]).append('\n'); }
        }
        System.out.println("RFC 3986 5.4: " + rfc.length + " examples; function misses " + fnMiss);
        System.out.print(misses);

        URL r0 = new URL(roots[0]);
        for (String r : extraRel) {
            String raw;
            try { URL u = resolve(r0, r, true); raw = u.toExternalForm() + " ok=" + okConn(u.toExternalForm()) + " jdk=" + jdkConn(u.toExternalForm()); }
            catch (Throwable e) { raw = "ERR " + e.getClass().getSimpleName(); }
            System.out.printf("   X %-40s fn=%s%n     %-40s red=%s | pag=%s | red(URL(b,r))=%s%n", "[" + Corpus6n.show(r) + "]", Corpus6n.show(raw), "",
                Corpus6n.show(caller(r0, r, true, false)), Corpus6n.show(caller(r0, r, true, true)), Corpus6n.show(caller(r0, r, false, false)));
        }

        int rows = 0, followed = 0, trustedRows = 0, aRed = 0, userRed = 0, okRefused = 0, jdkRefused = 0, logRed = 0, evRed = 0, hostRed = 0;
        Map<String, Integer> verdicts = new TreeMap<>();
        Map<String, Integer> bad = new TreeMap<>();
        Map<String, Integer> refusedClasses = new TreeMap<>();
        for (String rs : roots) {
            URL root = new URL(rs);
            String rok = okConn(root.toExternalForm()), rjdk = jdkConn(root.toExternalForm());
            List<String> sps = new ArrayList<>();
            for (String t : Corpus6n.spellings(root)) sps.add(t.substring(2));
            sps.addAll(extraRel);
            sps.addAll(Arrays.asList(rfc));
            for (String sp : sps) {
                for (String suffix : new String[] {"", Corpus6n.SUFFIX}) {
                    String ref = sp + suffix;
                    // the WARN record (REDIR-18/28) and every logged or emitted Location header: redactUrlValue of the raw value
                    if (!suffix.isEmpty()) {
                        String out = Corpus6n.modelValue(ref);
                        if (Corpus6n.leaks(out, ref, root)) { logRed++; Corpus6n.bump(bad, "log " + Corpus6n.show(ref) + " -> " + Corpus6n.show(out)); }
                    }
                    for (int abs = 0; abs < 2; abs++) {
                        for (int pg = 0; pg < 2; pg++) {
                            rows++;
                            String v = caller(root, ref, abs == 0, pg == 1);
                            String key = v.startsWith("F|") ? "F-" + (v.startsWith("F|true") ? "trusted" : "untrusted") : v;
                            Corpus6n.bump(verdicts, key);
                            if (!v.startsWith("F|")) continue;
                            followed++;
                            boolean trusted = v.startsWith("F|true");
                            String sent = v.substring(v.indexOf('|', 2) + 1);
                            String ok = okConn(sent), jdk = jdkConn(sent);
                            if (ok.equals("REFUSED")) { okRefused++; Corpus6n.bump(refusedClasses, "ok  " + Corpus6n.show(sp) + " :: " + Corpus6n.show(okWhy(sent))); }
                            if (jdk.startsWith("REFUSED")) { jdkRefused++; Corpus6n.bump(refusedClasses, "jdk " + jdk + " " + Corpus6n.show(sp)); }
                            if (trusted) {
                                trustedRows++;
                                if ((!ok.equals("REFUSED") && !ok.equals(rok)) || (!jdk.startsWith("REFUSED") && !jdk.equals(rjdk))) {
                                    aRed++; Corpus6n.bump(bad, "a " + (pg == 1 ? "pag " : "red ") + rs + " <- " + Corpus6n.show(sp) + " sent=" + Corpus6n.show(sent) + " ok=" + ok + " jdk=" + jdk);
                                }
                            }
                            if (!trusted || pg == 0) {
                                String ou = okUser(sent), uu = Corpus6n.uriUser(sent);
                                if (!ou.equals(":") || uu != null) { userRed++; Corpus6n.bump(bad, "user " + (pg == 1 ? "pag " : "red ") + Corpus6n.show(sp) + " sent=" + Corpus6n.show(sent)); }
                            }
                            // the followed hop's URL in logs and RedirectFollowed.to: redact(URL) model
                            URL su = new URL(sent);
                            String red = Corpus6n.model(su);
                            if (Corpus6n.leaks(red, sent, null)) { evRed++; Corpus6n.bump(bad, "event " + Corpus6n.show(sp) + " -> " + Corpus6n.show(red)); }
                            // the redacted text names where OkHttp sends it
                            if (!ok.equals("REFUSED")) {
                                String want2 = okConn(Corpus6n.strip(su).toExternalForm()), got = red.equals(Corpus6n.SENTINEL) ? "SENTINEL" : okConn(red);
                                if (!want2.equals(got)) { hostRed++; Corpus6n.bump(bad, "host " + Corpus6n.show(sp) + " want=" + want2 + " got=" + got); }
                            }
                        }
                    }
                }
            }
        }
        System.out.println("corpus rows=" + rows + " followed=" + followed + " trusted=" + trustedRows
            + " a(trusted, a transport connects elsewhere)=" + aRed + " userinfo-on-wire=" + userRed
            + " followed-but-OkHttp-refuses=" + okRefused + " followed-but-JDK-refuses=" + jdkRefused
            + " log-leaks=" + logRed + " event-leaks=" + evRed + " redacted-host-differs=" + hostRed);
        System.out.println("verdicts " + verdicts);
        int shown = 0;
        for (String k : bad.keySet()) if (shown++ < Integer.getInteger("bad", 40)) System.out.println("     BAD " + k);
        System.out.println("followed rows a transport refuses, by class (" + refusedClasses.size() + "):");
        shown = 0;
        for (Map.Entry<String, Integer> e : refusedClasses.entrySet()) if (shown++ < Integer.getInteger("show", 60)) System.out.println("     " + e.getValue() + "x " + e.getKey());
        System.exit(0);
    }

    static String repeat(char c, int n) { StringBuilder b = new StringBuilder(); for (int i = 0; i < n; i++) b.append(c); return b.toString(); }
}
