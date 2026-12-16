public class Brackets {
  public static void main(String[] a) {
    StringBuilder sb = new StringBuilder(System.getProperty("java.version"));
    for (String t : new String[]{"http://h/p?page[number]=2", "http://h/a[b]", "http://h/p#x[1]", "https://é@h/p2", "http://h/café"}) {
      String r; try { new java.net.URI(t); r = "accepts"; } catch (Exception e) { r = "rejects"; }
      sb.append(" | ").append(t.replaceAll("[^\\x20-\\x7e]", "?")).append(" ").append(r);
    }
    System.out.println(sb);
  }
}
