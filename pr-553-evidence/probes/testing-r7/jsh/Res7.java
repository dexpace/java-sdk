import java.net.*;
public class Res7 {
  static String uri(String s) { try { URI u = new URI(s); return "URI ok host=" + u.getHost() + " auth=" + u.getRawAuthority() + " path=" + u.getRawPath(); } catch (URISyntaxException e) { return "URI rejects: " + e.getMessage(); } }
  public static void main(String[] a) throws Exception {
    URL base = new URL("https://api.example/v1/items?page=1");
    String[] refs = {"//", "///h/p", "///localhost:8080/p", "?page=2", "/v1/../v2", "../../../x", "//api.example/a/./b/../c", "::not a url::", "not a url", "/a b", "https://B\\@A/"};
    for (String r : refs) {
      String line = "ref=[" + r + "] ";
      try { URL u = new URL(base, r); line += "URL(base,ref)=" + u + " host=[" + u.getHost() + "] path=[" + u.getPath() + "] | " + uri(u.toString()); }
      catch (Exception e) { line += "URL(base,ref) throws " + e; }
      System.out.println(line);
    }
    // the text an RFC 3986 resolver would produce
    for (String s : new String[] {"https://", "https:///h/p", "https:///localhost:8080/p"}) System.out.println("resolved3986=[" + s + "] " + uri(s) + " | URL.host=[" + new URL(s).getHost() + "]");
    // a204323 URI.resolve
    URI b = new URI("https://api.example/v1/items?page=1");
    for (String r : new String[] {"//", "///h/p"}) { try { System.out.println("URI.resolve(" + r + ")=" + b.resolve(r)); } catch (Exception e) { System.out.println("URI.resolve(" + r + ") throws " + e); } }
  }
}
