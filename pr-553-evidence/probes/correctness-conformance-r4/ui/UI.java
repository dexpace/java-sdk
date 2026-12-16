import java.net.*;
public class UI {
  public static void main(String[] a) throws Exception {
    String chars = "-._~%!$&'()*+,;=:[]@";
    for (char c : chars.toCharArray()) {
      String s = "https://a" + c + "b@ibm.example/p";
      try {
        URL u = new URL(s);
        System.out.println(c + " URL host=" + u.getHost() + " auth=" + u.getAuthority() + " ui=" + u.getUserInfo() + " port=" + u.getPort());
      } catch (Exception e) { System.out.println(c + " URL threw " + e); }
    }
    for (String s : new String[]{"https://ibm.example:/p", "https://ibm.example:0443/p", "https://é@ibm.example/p", "https://bücher.example/p"}) {
      try { URL u = new URL(s); System.out.println(s + " host=" + u.getHost() + " auth=" + u.getAuthority() + " port=" + u.getPort() + " def=" + u.getDefaultPort()); }
      catch (Exception e) { System.out.println(s + " threw " + e); }
    }
  }
}
