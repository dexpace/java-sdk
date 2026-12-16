import java.net.*;
public class Chk2 { public static void main(String[] a) throws Exception {
  System.out.println(new URL(new URL("http://h/v2"), "../../../x") + " " + Fix3986.resolve("http://h/v2", "../../../x"));
}}
