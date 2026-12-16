public class UriRes {
  public static void main(String[] a) throws Exception {
    java.net.URI b = new java.net.URI("http://h:1/v1/items?page=1");
    for (String r : new String[]{"//", "///h/p", "////h/p"}) {
      String o; try { o = b.resolve(r).toString(); } catch (Exception e) { o = e.getClass().getSimpleName() + ": " + e.getMessage(); }
      System.out.println("[" + r + "] URI.resolve -> " + o);
    }
  }
}
