/** Runs a Rows scenario body with real threads, without Lincheck: n times, counting failures. */
public final class Stress {
    public static void main(String[] a) {
        Runnable body = Rows.scenario(a[0]); int n = Integer.parseInt(a[1]); int fails = 0; String first = null;
        for (int i = 0; i < n; i++) { try { body.run(); } catch (AssertionError e) { fails++; if (first == null) first = e.getMessage(); } }
        System.out.println(a[0] + " stress " + n + ": " + fails + " failures" + (first == null ? "" : " (" + first + ")"));
    }
}
