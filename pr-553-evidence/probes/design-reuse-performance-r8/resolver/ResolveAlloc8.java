/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 * SPDX-License-Identifier: MIT
 */
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.URL;

/** Bytes allocated per resolution: a204323's Redirect (URI.resolve then toURL) against SD-59's resolver sketch. */
public class ResolveAlloc8 {
    static final com.sun.management.ThreadMXBean MX =
        (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    static URL base(URL base, String loc) throws Exception {
        return base.toURI().resolve(loc).toURL();
    }

    // SD-59 at 4ade8be: URL(base, ref); a reference with no authority and an empty path keeps the base's path; any other has the
    // dot segments of its resolved path removed; then java.net.URI must accept the text and java.net.URI must read a host and a port in 1-65535 from it, its userinfo removed.
    static URL sd59(URL base, String ref) throws Exception {
        URL u = new URL(base, ref);
        String text;
        if (ref.startsWith("?")) {
            text = base.getProtocol() + "://" + base.getAuthority() + base.getPath() + ref;
        } else {
            String p = u.getPath();
            String q = u.getQuery();
            String clean = removeDotSegments(p);
            text = (clean == p) ? u.toString()
                : u.getProtocol() + "://" + u.getAuthority() + clean + (q == null ? "" : "?" + q);
        }
        URI uri = new URI(text);
        URL r = (text.equals(u.toString())) ? u : new URL(text);
        URI h = (r.getUserInfo() == null) ? uri : new URI(text.replace(r.getUserInfo() + "@", "")); if (h.getHost() == null || h.getHost().isEmpty() || h.getPort() == 0 || h.getPort() > 65535) throw new IllegalArgumentException("no host or port");
        return r;
    }

    // RFC 3986 section 5.2.4; returns its input when the path holds no dot segment.
    static String removeDotSegments(String in) {
        if (in.indexOf("/.") < 0 && !in.startsWith(".")) return in;
        StringBuilder out = new StringBuilder(in.length());
        String s = in;
        while (!s.isEmpty()) {
            if (s.startsWith("../")) s = s.substring(3);
            else if (s.startsWith("./")) s = s.substring(2);
            else if (s.startsWith("/./")) s = s.substring(2);
            else if (s.equals("/.")) s = "/";
            else if (s.startsWith("/../") || s.equals("/..")) {
                s = s.equals("/..") ? "/" : s.substring(3);
                int i = out.lastIndexOf("/");
                out.setLength(i < 0 ? 0 : i);
            } else if (s.equals(".") || s.equals("..")) s = "";
            else {
                int start = s.startsWith("/") ? 1 : 0;
                int j = s.indexOf('/', start);
                if (j < 0) j = s.length();
                out.append(s, 0, j);
                s = s.substring(j);
            }
        }
        return out.toString();
    }

    public static void main(String[] a) throws Exception {
        URL b = new URL("https://api.example.com/v1/items?page=1");
        String[] refs = {"/v2/items?page=2", "?page=2", "../x", "https://other.example.com/a/b"};
        long tid = Thread.currentThread().getId();
        for (String ref : refs) {
            for (String which : new String[]{"a204323", "sd59"}) {
                for (int i = 0; i < 200_000; i++) { if (which.equals("sd59")) sd59(b, ref); else base(b, ref); }
                int n = 200_000;
                long b0 = MX.getThreadAllocatedBytes(tid);
                for (int i = 0; i < n; i++) { if (which.equals("sd59")) sd59(b, ref); else base(b, ref); }
                long b1 = MX.getThreadAllocatedBytes(tid);
                System.out.printf("%s %-32s %-8s %6.0f B per resolve -> %s%n", System.getProperty("java.version"), ref, which,
                    (b1 - b0) / (double) n, which.equals("sd59") ? sd59(b, ref) : base(b, ref));
            }
        }
    }
}
