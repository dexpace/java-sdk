// An invocation counter that survives Lincheck's restore of static state between invocations.
public final class Cnt {
    public static void inc() { String v = System.getProperty("lin.cnt", "0"); System.setProperty("lin.cnt", Integer.toString(Integer.parseInt(v) + 1)); }
    public static int get() { return Integer.parseInt(System.getProperty("lin.cnt", "0")); }
    public static void reset() { System.setProperty("lin.cnt", "0"); }
}
