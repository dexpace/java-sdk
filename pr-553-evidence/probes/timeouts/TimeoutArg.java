import java.net.URI; import java.net.http.HttpRequest; import java.time.Duration;
public final class TimeoutArg { public static void main(String[] a) {
  for (Duration d : new Duration[]{Duration.ZERO, Duration.ofNanos(1), Duration.ofMillis(-1)}) {
    try { HttpRequest.newBuilder(URI.create("http://x/")).timeout(d).build(); System.out.println(d + " accepted"); }
    catch (Exception e) { System.out.println(d + " -> " + e); } } } }
