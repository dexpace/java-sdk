import java.net.URL;
import java.net.URI;
import okhttp3.HttpUrl;

public class EmptyHost {
    // SD-40 as written, with the empty-host clause switchable. Scan: ASCII letters, digits, -._~%!$&'()*+,;=:[]@
    static String origin(URL u, boolean emptyHostClause) {
        String a = u.getAuthority();
        if (a == null) return null;                                   // no authority
        if (emptyHostClause && (u.getHost() == null || u.getHost().isEmpty())) return null;
        for (char c : a.toCharArray()) {
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || "-._~%!$&'()*+,;=:[]@".indexOf(c) >= 0;
            if (!ok) return null;
        }
        String scheme = u.getProtocol().toLowerCase();
        int port = u.getPort() != -1 ? u.getPort() : (scheme.equals("https") ? 443 : 80);
        String host = u.getHost() == null ? "" : u.getHost();
        StringBuilder h = new StringBuilder();
        for (char c : host.toCharArray()) h.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
        return scheme + "://" + h + ":" + port;
    }
    public static void main(String[] args) throws Exception {
        String[][] pairs = {
            {"https://bob@corp.example:S3CR3T@api.example/v1/items", "https://x@y@evil.example/cb"},
            {"https://a@b@127.0.0.1:8443/x", "https://a@b@127.0.0.1:9443/x"},
        };
        for (String[] p : pairs) {
            URL root = new URL(p[0]);
            URL hop = new URL(root, p[1]);
            HttpUrl okRoot = HttpUrl.parse(root.toExternalForm()), okHop = HttpUrl.parse(hop.toExternalForm());
            System.out.println("root=" + p[0] + " URL.authority=" + root.getAuthority() + " URL.host='" + root.getHost() + "' port=" + root.getPort()
                + " ok=" + (okRoot == null ? null : okRoot.host() + ":" + okRoot.port()));
            System.out.println("  hop=" + hop + " URL.host='" + hop.getHost() + "' ok=" + (okHop == null ? null : okHop.host() + ":" + okHop.port()));
            String r1 = origin(root, true), h1 = origin(hop, true), r0 = origin(root, false), h0 = origin(hop, false);
            System.out.println("  withClause root=" + r1 + " hop=" + h1 + " trusted=" + (r1 != null && r1.equals(h1)));
            System.out.println("  clauseDropped root=" + r0 + " hop=" + h0 + " trusted=" + (r0 != null && r0.equals(h0)));
        }
        System.out.println("java.version=" + System.getProperty("java.version"));
    }
}
