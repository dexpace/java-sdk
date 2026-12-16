import java.net.*;
public class Chk { public static void main(String[] a) throws Exception {
  System.out.println(new URL(new URL("http://h/v2"), "../../x") + " " + new URI("http://h/v2").resolve("../../x") + " " + Fix3986.resolve("http://h/v2", "../../x"));
  System.out.println(Fix3986.resolve("http://h/v1/items?page=1", "//h2/a/./b/../c") + " " + Fix3986.resolve("http://h/v1/items?page=1", "../../../x"));
}}
