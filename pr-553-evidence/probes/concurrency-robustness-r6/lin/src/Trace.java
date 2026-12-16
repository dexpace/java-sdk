import org.jetbrains.lincheck.Lincheck;
/** Prints Lincheck's whole failure report for one scenario. */
public final class Trace {
    public static void main(String[] a) {
        Runnable body = Rows.scenario(a[0]);
        try { Lincheck.runConcurrentTest(Integer.parseInt(a[1]), body); System.out.println("no failure"); }
        catch (Throwable t) { System.out.println(t.getMessage()); }
    }
}
