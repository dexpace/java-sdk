import java.net.*; import java.net.http.*;
public class Ok {
  public static void main(String[] a) throws Exception {
    for (String s : new String[]{"http://localhost:0/p", "http://localhost:65536/p"}) {
      String o; try { o = okhttp3.HttpUrl.get(s).toString(); } catch (Exception e) { o = e.getClass().getSimpleName() + ": " + e.getMessage(); }
      String j; try { HttpRequest r = HttpRequest.newBuilder(URI.create(s)).build(); HttpClient c = HttpClient.newHttpClient(); c.send(r, HttpResponse.BodyHandlers.ofString()); j = "sent"; } catch (Exception e) { j = e.getClass().getSimpleName() + ": " + e.getMessage(); }
      System.out.println(s + " | OkHttp " + o + " | JDK " + j);
    }
  }
}
