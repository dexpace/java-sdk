import java.time.*; import java.time.format.*; import java.util.Locale;
public class YY { public static void main(String[] a) {
  DateTimeFormatter f = DateTimeFormatter.ofPattern("EEEE, dd-MMM-yy HH:mm:ss zzz", Locale.US);
  System.out.println(ZonedDateTime.parse("Sunday, 06-Nov-94 08:49:37 GMT", f));
  System.out.println(System.getProperty("java.version"));
}}
