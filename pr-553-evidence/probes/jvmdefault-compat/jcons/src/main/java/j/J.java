package j;
import p.Probe;
public class J implements Probe {
    public int required(int x) { return x * 100; }
    public static void main(String[] a) { System.out.println("java impl withDefault(1)=" + new J().withDefault(1)); }
}
