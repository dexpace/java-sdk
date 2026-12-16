import java.net.*;
public class ResolveShow {
    public static void main(String[] a) throws Exception {
        URL base = new URL("https://api.example/v1/items?page=1");
        String[] refs = {"?page=2", "/v1/../v2", "/..//evil.example/p", "..//evil.example/p", "./..//evil.example/p", "/.//evil.example/p", "https:evil.example/p", "https:/evil.example/p", "https:///evil.example/p", "//evil.example\\@api.example/p", "/v1/..;/x", "", "//"};
        for (String r : refs) {
            String s1, s2;
            try { URL u = Corpus6.sd59(base, r, true); s1 = u.toExternalForm() + " host=" + u.getHost() + " ok=" + Corpus6.ok(u.toExternalForm()) + " origin=" + Corpus6.origin(u); } catch (Exception e) { s1 = "ERR " + e; }
            try { URL u = Corpus6.sd59(base, r, false); s2 = u.toExternalForm() + " origin=" + Corpus6.origin(u); } catch (Exception e) { s2 = "ERR " + e; }
            System.out.printf("%-30s abs-as-written: %s%n%-30s URL(base,ref):  %s%n", r, s1, "", s2);
        }
    }
}
