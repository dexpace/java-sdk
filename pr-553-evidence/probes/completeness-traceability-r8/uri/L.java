import java.net.*;
public class L {
  public static void main(String[] a) throws Exception {
    URL base = new URL("https://ibm.example/v1/items");
    String[] refs = {"https://ıbm.example/p", "https://İbm.example/p", "https://ibm.example./p", "https://IBM.EXAMPLE:443/p"};
    for (String r : refs) {
      String out;
      try {
        URL u = new URL(base, r);
        String noUser = u.toString();
        URI uri = new URI(noUser);
        out = "URL.host=" + u.getHost() + " URI.host=" + uri.getHost() + " URI.authority=" + uri.getRawAuthority();
      } catch (Exception e) { out = e.getClass().getSimpleName() + ": " + e.getMessage(); }
      System.out.println(r + " -> " + out);
    }
  }
}
