import java.net.*;
public class UrlAlone {
  public static void main(String[] a) throws Exception {
    URL base = new URL("http://a/b/c/d;p?q");
    StringBuilder miss = new StringBuilder(); int n = 0;
    for (String[][] set : new String[][][]{RuleAsWritten.NORMAL, RuleAsWritten.ABNORMAL}) for (String[] t : set) {
      if (t[0].equals("g:h") || t[0].equals("http:g")) continue;
      n++;
      String got; try { got = new URL(base, t[0]).toExternalForm(); } catch (Exception e) { got = "EX"; }
      if (!got.equals(t[1])) miss.append(" ").append(t[0]).append("->").append(got);
    }
    System.out.println(System.getProperty("java.version") + " relative examples " + n + "; URL(base, ref) misses:" + miss);
  }
}
