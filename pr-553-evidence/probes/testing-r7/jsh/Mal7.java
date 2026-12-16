import java.net.*;
public class Mal7 {
  public static void main(String[] a) throws Exception {
    URL base = new URL("https://api.example/v1/items?page=1");
    String[] refs = {"http://[::1/p", "http://h:x/p", "http://h:99999999999/p", "https://B\\@A/", "foo://h/p", "https://h%zz/p", "http://h:-1/p"};
    for (String r : refs) {
      String line = "ref=[" + r + "] ";
      try { URL u = new URL(base, r); line += "URL ok=" + u + " host=[" + u.getHost() + "]"; } catch (Exception e) { line += "URL throws " + e.getClass().getSimpleName() + ": " + e.getMessage(); }
      try { new URI(r); line += " | URI ok"; } catch (URISyntaxException e) { line += " | URI rejects"; }
      System.out.println(line);
    }
  }
}
