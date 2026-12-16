package proto;

import org.jetbrains.lincheck.Lincheck;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A pipeline used through asTransport(): outer call O, nested call I bound to O (registered in O's table), I's transport
 * registering its native abort as I's attempt hook. Does an abort of O after I committed its response, or a fire of the
 * response's abort handle once O delivered it, reach I's exchange? TEXT: nothing but the registration links O to I.
 * FIX (-Dfix=true): once I returns its response, asTransport() registers on O's attempt one hook firing I's delivered
 * handle (I's delivered attempt's hooks). Usage: NestedHandle seq | NestedHandle race <invocations>.
 */
public final class NestedHandle {
    static final boolean FIX = Boolean.getBoolean("fix");
    /** Plant: the hook reads the response's handle field when it fires, after the outer engine reset it to the outer call. */
    static final boolean READS_FIELD = Boolean.getBoolean("plant.HOOK_READS_FIELD");
    /** The response's handle field: each engine writes its own call before delivering. */
    static volatile CallState handleField;
    static final CallState.Marker DELIVERED = new CallState.Marker("delivered");

    /** The delivered response's abort handle of call c: fires c's delivered attempt's hooks once (SD-83's close). */
    static void fireHandle(CallState c) { c.fireHooks(DELIVERED); }

    /** asTransport().execute(request, o): runs i bound to o, its transport registering the exchange's abort. */
    static boolean nested(CallState o, CallState i, AtomicInteger exchangeAborts) {
        o.registerBound(i);                                   // refused: i is cancelled with o's abort
        i.registerHook(exchangeAborts::incrementAndGet);      // the inner transport's onAbort (runs at once if aborted)
        if (!i.markDone()) return false;                      // i ends with its abort; its cancel fired the hook
        handleField = i;                                      // the nested engine writes its call before returning
        if (FIX) o.registerHook(READS_FIELD ? () -> fireHandle(handleField) : () -> fireHandle(i)); // the fix
        return true;                                          // the response goes back to o's engine
    }

    public static void main(String[] a) throws Exception {
        if (a[0].equals("seq")) {
            // (1) O cancelled while its engine holds I's response (an outer hook or interceptor reading the body)
            CallState o = new CallState(Runnable::run), i = new CallState(Runnable::run); AtomicInteger ex = new AtomicInteger();
            boolean delivered = nested(o, i, ex);
            o.cancel(CallState.CANCELLED);
            System.out.printf("fix=%s (1) O cancelled holding I's response: I delivered=%s, exchange aborts=%d%n", FIX, delivered, ex.get());
            // (2) O delivered the response; the caller closes its SSE stream from another thread: O's handle fires
            CallState o2 = new CallState(Runnable::run), i2 = new CallState(Runnable::run); AtomicInteger ex2 = new AtomicInteger();
            nested(o2, i2, ex2);
            boolean oDelivered = o2.markDone();
            handleField = o2;                                 // the outer engine writes its own call before delivering
            fireHandle(handleField); // each engine writes its own call into the response before delivery: the caller holds O's
            System.out.printf("fix=%s (2) O delivered=%s, its handle fired: exchange aborts=%d%n", FIX, oDelivered, ex2.get());
            // (3) O's late cancel after O delivered aborts nothing (ASYNC-20)
            o2.cancel(CallState.CANCELLED);
            CallState o3 = new CallState(Runnable::run), i3 = new CallState(Runnable::run); AtomicInteger ex3 = new AtomicInteger();
            nested(o3, i3, ex3); o3.markDone(); o3.cancel(CallState.CANCELLED);
            System.out.printf("fix=%s (3) O delivered, then cancelled: exchange aborts=%d%n", FIX, ex3.get());
            return;
        }
        int inv = Integer.parseInt(a[1]);
        try {
            Lincheck.runConcurrentTest(inv, () -> {
                CallState o = new CallState(Runnable::run), i = new CallState(Runnable::run); AtomicInteger ex = new AtomicInteger();
                Thread t1 = new Thread(() -> nested(o, i, ex)), t2 = new Thread(() -> o.cancel(CallState.CANCELLED));
                t1.start(); t2.start();
                try { t1.join(); t2.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                if (ex.get() != 1) throw new AssertionError("O cancelled, I's exchange aborted " + ex.get() + " times");
            });
            System.out.printf("fix=%s race inv=%d: no failure%n", FIX, inv);
        } catch (Throwable t) {
            String m = String.valueOf(t.getMessage()); int k = m.indexOf("AssertionError:");
            System.out.printf("fix=%s race inv=%d: FAILED %s%n", FIX, inv, k >= 0 ? m.substring(k, Math.min(m.length(), k + 80)).split("\n")[0] : t.toString());
        }
    }
}
