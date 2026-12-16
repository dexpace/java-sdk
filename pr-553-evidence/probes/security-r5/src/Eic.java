public class Eic { public static void main(String[] a) {
  String[][] p = {{"api.example","apı.example"},{"api.example","apİ.example"},{"strasse.kiosk.example","straſſe.kiosk.example"},{"strasse.kiosk.example","strasse.Kiosk.example"}};
  for (String[] x : p) System.out.println(x[1] + " equalsIgnoreCase " + x[0] + " = " + x[0].equalsIgnoreCase(x[1]));
}}
