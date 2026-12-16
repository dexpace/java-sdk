import java.net.*;
public class NonAscii { public static void main(String[] a) throws Exception {
  String base = "https://api.example.com/v1/items?page=1";
  for (String r : new String[]{"https://é@api.example.com/p2", "https://ué:p@api.example.com/p2", "https://a@b@api.example.com/p2"}) {
    URL u = new URL(new URL(base), r);
    String v; try { URI x = new URI(u.toExternalForm()); v = "URI ok host=" + x.getHost() + " userinfo=" + x.getRawUserInfo(); } catch (URISyntaxException e) { v = "URI rejects"; }
    System.out.println(System.getProperty("java.version") + " URL host=" + u.getHost() + " authority=" + u.getAuthority().replace('é','E') + " ; " + v.replace('é','E'));
  }
}}
