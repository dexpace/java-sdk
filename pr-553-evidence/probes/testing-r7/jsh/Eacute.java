import java.net.*;
public class Eacute {
  public static void main(String[] a) throws Exception {
    String s = "https://é@api.example/p2";
    try { URI u = new URI(s); System.out.println("URI ok userInfo=" + u.getRawUserInfo() + " host=" + u.getHost()); } catch (Exception e) { System.out.println("URI rejects " + e.getMessage()); }
    try { URL u = new URL(new URL("https://api.example/p1"), s); System.out.println("URL ok host=" + u.getHost() + " userInfo=" + u.getUserInfo()); } catch (Exception e) { System.out.println("URL throws " + e); }
  }
}
