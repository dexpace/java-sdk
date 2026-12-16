import java.net.*;
public class Chk3 { public static void main(String[] a) throws Exception {
  System.out.println(new URI("http://h/v2").resolve("../../../x") + " " + new URI("http://h/v2").resolve("../../x"));
}}
