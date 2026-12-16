import java.net.*;
public class Res {
  public static void main(String[] a) throws Exception {
    URL base = new URL("https://api.example.com/v1/items?page=1");
    for (String ref : new String[]{"?page=2", "/v1/../v2", "../v2", "/v1/./x", "https:h/p", "https://evil.example/a/../b"}) {
      System.out.println(ref + " -> URL: " + new URL(base, ref) + " | URI.resolve: " + base.toURI().resolve(ref));
    }
  }
}
