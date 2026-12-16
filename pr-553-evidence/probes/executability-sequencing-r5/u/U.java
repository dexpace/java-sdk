public class U {
  public static void main(String[] a) throws Exception {
    String[] s = {"https://straße.kiosk.example/", "https://ıbm.example/", "https://İbm.example/", "https://ibm.example./", "https://B\\@A/"};
    for (String x : s) {
      String h; try { h = String.valueOf(new java.net.URI(x).getHost()); } catch (Exception e) { h = "URI rejects: " + e.getClass().getSimpleName(); }
      String uh; try { uh = new java.net.URL(x).getHost(); } catch (Exception e) { uh = "URL rejects"; }
      System.out.println(x + " -> URI.host=" + h + " URL.host=" + uh);
    }
  }
}
