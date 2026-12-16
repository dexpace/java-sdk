import java.net.*;
import java.util.*;
/** Rows URI accepts as resolved (userinfo in) whose stripped hop URI rejects or reads with no host (the JDK transport would refuse it). */
public class StripUri {
  public static void main(String[] a) throws Exception {
    String[] roots = {"https://api.example/v1/items?page=1", "http://api.example/", "https://api.example:8443/", "https://[::1]/", "https://[fe80::1%25eth0]:8443/", "https://user@api.example/", "https://strasse.kiosk.example/"};
    int n = 0, bad = 0; Set<String> show = new TreeSet<>();
    for (String rs : roots) { URL root = new URL(rs);
      List<String> sps = new ArrayList<>(); for (String t : Corpus6.spellings(root)) sps.add(t.substring(2));
      for (String sp : sps) for (String suf : new String[]{"", Corpus6.SUFFIX}) for (boolean abs : new boolean[]{true, false}) {
        URL x; try { x = Corpus7.resolve(root, sp + suf, abs); } catch (Throwable e) { continue; }
        if (Corpus7.uriRejects(x.toExternalForm())) continue;
        String s = x.getProtocol().toLowerCase(); if (!s.equals("http") && !s.equals("https")) continue;
        URL st = Corpus6.strip(x); if (st.getHost() == null || st.getHost().isEmpty()) continue;
        n++;
        String ss = st.toExternalForm();
        if (Corpus7.uriRejects(ss) || Corpus6.uri(ss).equals("REFUSED")) { bad++; show.add(Corpus6.show(sp) + " -> " + Corpus6.show(ss) + " uriRejects=" + Corpus7.uriRejects(ss)); }
      } }
    System.out.println("java " + System.getProperty("java.version") + " followed=" + n + " strippedRefusedByJdkAdapter=" + bad);
    int k = 0; for (String s : show) if (k++ < 25) System.out.println("   " + s);
    System.out.println("   distinct=" + show.size());
  } }
