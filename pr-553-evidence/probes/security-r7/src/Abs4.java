import java.net.*;
public class Abs4 { public static void main(String[] a) throws Exception {
  URL base = new URL("https://api.example/v1/items?page=1");
  for (String r : new String[]{"https:////h/p", "https://///h/p", "HTTPS:////h/p", "http:////h/p"}) {
    String w, b; try { URL x = new URL(r); w = x.toExternalForm() + " host='" + x.getHost() + "'"; } catch (Exception e) { w = "ERR " + e; }
    try { URL x = new URL(base, r); b = x.toExternalForm() + " host='" + x.getHost() + "'"; } catch (Exception e) { b = "ERR " + e; }
    String u; try { u = new URI(base.toExternalForm()).resolve(r).toString(); } catch (Exception e) { u = "ERR " + e; }
    System.out.println(r + "  URL(ref)=" + w + "  URL(base,ref)=" + b + "  URI.resolve=" + u);
  } } }
