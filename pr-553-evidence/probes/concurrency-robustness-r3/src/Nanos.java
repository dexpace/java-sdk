import java.time.Duration;
public class Nanos { public static void main(String[] a) {
  try { System.out.println(Duration.ofSeconds(Long.MAX_VALUE).toNanos()); } catch (ArithmeticException e) { System.out.println("toNanos: " + e); }
  try { System.out.println(Duration.ofDays(106_752).toNanos()); } catch (ArithmeticException e) { System.out.println("106752 d: " + e); }
  System.out.println("106751 d: " + Duration.ofDays(106_751).toNanos());
}}
