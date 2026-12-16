public class Conf {
  public static void main(String[] a) {
    String[][] c = {{"http://h/v1/items?page=1","?page=2"},{"http://h/v1/items?page=1","/v1/../v2"},{"http://h/v1/items?page=1","../../../x"},
      {"http://h/v2","../../x"},{"http://h/repo/issues?page=1","?page=2"},{"http://h/v1/items?page=1","//h/a/./b/../c"},{"http://h/v1/items?page=1","</v1/../v2?page=2>".replaceAll("[<>]","")},
      {"http://h/v1/items?page=1","not a url"},{"http://h/v1/items?page=1","file:///etc/hosts"},{"http://h/v1/items?page=1","http://my_host/p2"},{"http://h/v1/items?page=1","////h/p"}};
    for (String[] x : c) System.out.println(x[0] + " + " + x[1] + " -> " + RuleX.resolve(x[0], x[1]));
  }
}
