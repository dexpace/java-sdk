import org.dexpace.sdk.core.util.DateTimeRfc1123;
public class Base314 { public static void main(String[] a) {
  String[] in = {"Sun, 06 Nov 1994 08:49:37 GMT", "Sunday, 06-Nov-94 08:49:37 GMT", "Sun Nov  6 08:49:37 1994"};
  for (String s : in) { try { System.out.println(s + " -> " + DateTimeRfc1123.parse(s)); } catch (Exception e) { System.out.println(s + " -> " + e.getClass().getSimpleName()); } }
}}
