import java.net.*;
public class Ports {
  public static void main(String[] a) throws Exception {
    String[] refs = {"http://h.example:0/p", "http://h.example:65535/p", "http://h.example:65536/p", "http://h.example:-1/p", "http://h.example:/p", "http://h.example:99999999999/p", "http://h.example:080/p", "http://h.example:+80/p"};
    for (String r : refs) {
      String u, i;
      try { URL x = new URL(new URL("https://base.example/v1/items"), r); u = "host=" + x.getHost() + " port=" + x.getPort(); } catch (Exception e) { u = e.getClass().getSimpleName() + ": " + e.getMessage(); }
      try { URI y = new URI(r); i = "host=" + y.getHost() + " port=" + y.getPort() + " auth=" + y.getRawAuthority(); } catch (Exception e) { i = e.getClass().getSimpleName() + ": " + e.getMessage(); }
      System.out.println(r + " | URL " + u + " | URI " + i);
    }
  }
}
