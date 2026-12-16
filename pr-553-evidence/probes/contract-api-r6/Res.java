import java.net.*;
public class Res {
  public static void main(String[] a) throws Exception {
    URI b = new URI("https://h/v1/items?page=1");
    URL u = new URL("https://h/v1/items?page=1");
    for (String r : new String[]{"?page=2", "/v1/../v2", "../../../x", "", "#f"}) {
      System.out.println("ref=[" + r + "] URI.resolve=" + b.resolve(r) + "  URL(base,ref)=" + new URL(u, r));
    }
  }
}
