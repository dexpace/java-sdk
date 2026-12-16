import org.jetbrains.lincheck.Lincheck;
import proto.CallState;
import proto.CallState.Fork;
import proto.CallState.Resp;
import proto.CallState.Scheduler;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/** One Lincheck scenario per row, over CallState's real primitives. Usage: Rows <scenario> <invocations>. */
public final class Rows {
    static final Executor DIRECT = Runnable::run;

    static void run(Runnable... actors) {
        Thread[] ts = new Thread[actors.length];
        for (int i = 0; i < actors.length; i++) ts[i] = new Thread(actors[i]);
        for (Thread t : ts) t.start();
        for (Thread t : ts) { try { t.join(); } catch (InterruptedException e) { throw new RuntimeException(e); } }
    }

    static void check(boolean ok, String row) { if (!ok) throw new AssertionError(row); }

    static Runnable scenario(String name) {
        switch (name) {
            case "flags": return () -> { // delivery against an abort (SD-27's flags word)
                CallState c = new CallState(DIRECT); Resp r = new Resp(); AtomicInteger hook = new AtomicInteger();
                c.registerHook(hook::incrementAndGet);
                run(() -> { if (c.markDone()) r.delivered = true; else r.close(); }, () -> c.cancel(CallState.CANCELLED));
                check(!(r.delivered && hook.get() > 0), "a hook ran on a delivered response");
                check(r.delivered || hook.get() == 1, "an aborted call ran its hook " + hook.get() + " times");
            };
            case "regionExit": return () -> { // ASYNC-4: no cancel's interrupt reaches a thread after it left its region
                CallState c = new CallState(DIRECT); boolean[] stale = new boolean[1];
                run(() -> {
                    try { c.enter(); c.exit(); } catch (java.io.InterruptedIOException refused) { /* entry refused */ }
                    stale[0] = Thread.currentThread().isInterrupted();
                }, () -> c.cancel(CallState.CANCELLED));
                check(!stale[0], "the worker's next task sees the cancel's interrupt");
            };
            case "priorFlag": return () -> { // ASYNC-4: a flag set before the cancel read it survives the region
                CallState c = new CallState(DIRECT); boolean[] kept = new boolean[1];
                run(() -> {
                    Thread.currentThread().interrupt(); // set before the cancel can read it
                    try { c.enter(); c.exit(); } catch (java.io.InterruptedIOException refused) { /* entry refused */ }
                    kept[0] = Thread.interrupted();
                }, () -> c.cancel(CallState.CANCELLED));
                check(kept[0], "the thread's own interrupt was cleared at the region's exit");
            };
            case "crossCall": return () -> { // ASYNC-4 across calls: a thread inside P's region keeps its own flag while it waits for X's table lock
                CallState p = new CallState(DIRECT), x = new CallState(DIRECT); boolean[] kept = new boolean[1];
                x.register(new Fork(null)); // X's table exists (a fork of X is registered)
                run(() -> {
                    boolean inP = true;
                    try { p.enter(); } catch (java.io.InterruptedIOException refused) { inP = false; }
                    Thread.currentThread().interrupt(); // its own interrupt, set before P's cancel reads its flag
                    if (inP) {
                        try { x.enter(); x.exit(); } catch (java.io.InterruptedIOException refused) { /* X refused */ }
                        p.exit();
                    }
                    kept[0] = Thread.interrupted();
                }, () -> p.cancel(CallState.CANCELLED), () -> x.register(new Fork(null)));
                check(kept[0], "the thread's own interrupt was cleared at P's region exit");
            };
            case "boundKind": return () -> { // CALL-6, SD-21: an abort by the parent's call deadline reaches its bound call as a deadline
                CallState o = new CallState(DIRECT), s = new CallState(DIRECT);
                o.registerBound(s);
                run(() -> {
                    boolean inO = true;
                    try { o.enter(); } catch (java.io.InterruptedIOException refused) { inO = false; }
                    if (inO) {
                        try { s.enter(); s.regionEndCheck(); s.exit(); } catch (java.io.InterruptedIOException refused) { /* S refused */ }
                        o.exit();
                    }
                    Thread.interrupted();
                }, () -> o.cancel(CallState.DEADLINE));
                check(s.abortBits() == CallState.DEADLINE, "the bound call ended with abort bits " + s.abortBits() + ", not its parent's deadline");
            };
            case "boundDepth2": return () -> { // depth 2: o <- s <- t, the thread in o's region and t's
                CallState o = new CallState(DIRECT), s = new CallState(DIRECT), t = new CallState(DIRECT);
                o.registerBound(s); s.registerBound(t);
                run(() -> {
                    boolean inO = true;
                    try { o.enter(); } catch (java.io.InterruptedIOException refused) { inO = false; }
                    if (inO) {
                        try { t.enter(); t.regionEndCheck(); t.exit(); } catch (java.io.InterruptedIOException refused) { /* T refused */ }
                        o.exit();
                    }
                    Thread.interrupted();
                }, () -> o.cancel(CallState.DEADLINE));
                check(t.abortBits() == CallState.DEADLINE, "the depth-2 bound call ended with abort bits " + t.abortBits() + ", not its grandparent's deadline");
            };
            case "boundDriver": return () -> { // a bound call's driver woken inside its parent's region
                CallState o = new CallState(DIRECT), s = new CallState(DIRECT);
                o.registerBound(s);
                run(() -> {
                    boolean inO = true;
                    try { o.enter(); } catch (java.io.InterruptedIOException refused) { inO = false; }
                    if (inO) { s.driverWakeCheck(); o.exit(); }
                    Thread.interrupted();
                }, () -> o.cancel(CallState.DEADLINE));
                check(s.abortBits() == CallState.DEADLINE, "the bound call ended with abort bits " + s.abortBits() + ", not its parent's deadline");
            };
            case "boundBothA": return () -> { // the driver wakes, then the call's region ends
                CallState o = new CallState(DIRECT), s = new CallState(DIRECT);
                o.registerBound(s);
                run(() -> {
                    boolean inO = true;
                    try { o.enter(); } catch (java.io.InterruptedIOException refused) { inO = false; }
                    if (inO) {
                        s.driverWakeCheck();
                        try { s.enter(); s.regionEndCheck(); s.exit(); } catch (java.io.InterruptedIOException refused) { /* S refused */ }
                        o.exit();
                    }
                    Thread.interrupted();
                }, () -> o.cancel(CallState.DEADLINE));
                check(s.abortBits() == CallState.DEADLINE, "the bound call ended with abort bits " + s.abortBits() + ", not its parent's deadline");
            };
            case "boundBothB": return () -> { // the call's region ends, then its driver wakes
                CallState o = new CallState(DIRECT), s = new CallState(DIRECT);
                o.registerBound(s);
                run(() -> {
                    boolean inO = true;
                    try { o.enter(); } catch (java.io.InterruptedIOException refused) { inO = false; }
                    if (inO) {
                        try { s.enter(); s.regionEndCheck(); s.exit(); } catch (java.io.InterruptedIOException refused) { /* S refused */ }
                        s.driverWakeCheck();
                        o.exit();
                    }
                    Thread.interrupted();
                }, () -> o.cancel(CallState.DEADLINE));
                check(s.abortBits() == CallState.DEADLINE, "the bound call ended with abort bits " + s.abortBits() + ", not its parent's deadline");
            };
            case "boundBothD2": return () -> { // depth 2 (o <- s <- t): t's region ends, then its driver wakes, inside o's region
                CallState o = new CallState(DIRECT), s = new CallState(DIRECT), t = new CallState(DIRECT);
                o.registerBound(s); s.registerBound(t);
                run(() -> {
                    boolean inO = true;
                    try { o.enter(); } catch (java.io.InterruptedIOException refused) { inO = false; }
                    if (inO) {
                        try { t.enter(); t.regionEndCheck(); t.exit(); } catch (java.io.InterruptedIOException refused) { /* T refused */ }
                        t.driverWakeCheck();
                        o.exit();
                    }
                    Thread.interrupted();
                }, () -> o.cancel(CallState.DEADLINE));
                check(t.abortBits() == CallState.DEADLINE, "the depth-2 bound call ended with abort bits " + t.abortBits() + ", not its grandparent's deadline");
            };
            case "boundBothD2A": return () -> { // depth 2: t's driver wakes, then t's region ends, inside o's region
                CallState o = new CallState(DIRECT), s = new CallState(DIRECT), t = new CallState(DIRECT);
                o.registerBound(s); s.registerBound(t);
                run(() -> {
                    boolean inO = true;
                    try { o.enter(); } catch (java.io.InterruptedIOException refused) { inO = false; }
                    if (inO) {
                        t.driverWakeCheck();
                        try { t.enter(); t.regionEndCheck(); t.exit(); } catch (java.io.InterruptedIOException refused) { /* T refused */ }
                        o.exit();
                    }
                    Thread.interrupted();
                }, () -> o.cancel(CallState.DEADLINE));
                check(t.abortBits() == CallState.DEADLINE, "the depth-2 bound call ended with abort bits " + t.abortBits() + ", not its grandparent's deadline");
            };
            case "boundKind2": return () -> { // boundKind with the actors in the other order
                CallState o = new CallState(DIRECT), s = new CallState(DIRECT);
                o.registerBound(s);
                run(() -> o.cancel(CallState.DEADLINE), () -> {
                    boolean inO = true;
                    try { o.enter(); } catch (java.io.InterruptedIOException refused) { inO = false; }
                    if (inO) {
                        try { s.enter(); s.regionEndCheck(); s.exit(); } catch (java.io.InterruptedIOException refused) { /* S refused */ }
                        o.exit();
                    }
                    Thread.interrupted();
                });
                check(s.abortBits() == CallState.DEADLINE, "the bound call ended with abort bits " + s.abortBits() + ", not its parent's deadline");
            };
            case "selfInterrupt": return () -> { // CALL-7: a cancel never interrupts the thread running it
                CallState c = new CallState(DIRECT); boolean[] set = new boolean[1];
                run(() -> {
                    try { c.enter(); c.cancel(CallState.DEADLINE); set[0] = Thread.currentThread().isInterrupted(); c.exit(); }
                    catch (java.io.InterruptedIOException e) { throw new RuntimeException(e); }
                    Thread.interrupted();
                });
                check(!set[0], "the cancel interrupted the thread running it");
            };
            case "hookRegister": return () -> { // ASYNC-3: a hook registered racing the abort runs once
                CallState c = new CallState(DIRECT); AtomicInteger hook = new AtomicInteger();
                run(() -> c.registerHook(hook::incrementAndGet), () -> c.cancel(CallState.CANCELLED));
                check(hook.get() == 1, "the hook ran " + hook.get() + " times");
            };
            case "hooksUnderLock": return () -> { // CALL-7: no hook runs under the region table's lock
                CallState c = new CallState(DIRECT); boolean[] under = new boolean[1];
                c.registerHook(() -> { CallState.Table t = c.tableOrNull(); under[0] |= t != null && t.lock.isHeldByCurrentThread(); });
                run(() -> c.cancel(CallState.CANCELLED));
                check(!under[0], "a hook ran under the table's lock");
            };
            case "leafNoStage": return () -> { // CALL-7, PIPE-57: the call ends
                CallState c = new CallState(DIRECT); CompletableFuture<Resp> stage = new CompletableFuture<>();
                run(() -> c.awaitStage(stage, null), () -> c.cancel(CallState.CANCELLED));
                check(c.future.isDone(), "the call never ended");
            };
            case "leafLate": return () -> { // ASYNC-5, PIPE-52: each Response delivered unclosed or closed once
                CallState c = new CallState(DIRECT); CompletableFuture<Resp> stage = new CompletableFuture<>(); Resp r = new Resp();
                run(() -> c.awaitStage(stage, null), () -> stage.complete(r), () -> c.cancel(CallState.CANCELLED));
                check(c.future.isDone(), "the call never ended");
                check(c.resumptions.get() <= 1, "resumed " + c.resumptions.get() + " times");
                check(r.delivered ? r.closes.get() == 0 : r.closes.get() == 1,
                        "response delivered=" + r.delivered + " closed " + r.closes.get() + " times");
            };
            case "timer": return () -> { // CALL-9: no timer holds its leaf once the call ends
                CallState c = new CallState(DIRECT); CompletableFuture<Resp> stage = new CompletableFuture<>(); Scheduler s = new Scheduler(false);
                run(() -> c.awaitStage(stage, s), () -> c.cancel(CallState.CANCELLED));
                check(c.future.isDone(), "the call never ended");
                check(s.last == null || !s.last.live(), "a live timer holds the leaf after the call ended");
            };
            case "dropOnFailure": return () -> { // ASYNC-3: an aborted call runs its attempt's hook once
                CallState c = new CallState(DIRECT); CompletableFuture<Resp> stage = new CompletableFuture<>(); AtomicInteger hook = new AtomicInteger();
                c.registerHook(hook::incrementAndGet);
                run(() -> c.awaitStage(stage, null), () -> c.cancel(CallState.CANCELLED));
                check(hook.get() == 1, "the aborted attempt's hook ran " + hook.get() + " times");
            };
            case "forkCancel": return () -> { // CALL-12: every fork of a cancelled call is cancelled or refused
                CallState c = new CallState(DIRECT); Fork f = new Fork(null);
                run(() -> c.register(f), () -> c.cancel(CallState.CANCELLED));
                check(f.isCancelled(), "a fork registered as its call was cancelled ran on");
            };
            case "forkOwner": return () -> { // SD-51: a fork created as its owner returns is cancelled or refused
                CallState c = new CallState(DIRECT); Fork owner = new Fork(null); c.register(owner); Fork f = new Fork(owner);
                run(() -> c.ownerReturns(owner), () -> c.register(f));
                check(f.isCancelled(), "a fork created as its owner returned ran on");
            };
            case "rejectSchedule": return () -> { // SD-25 (3): a continuation resumes at most once
                CallState c = new CallState(DIRECT); CompletableFuture<Resp> stage = new CompletableFuture<>(); Resp r = new Resp();
                run(() -> c.awaitStage(stage, new Scheduler(true)), () -> stage.complete(r));
                check(c.resumptions.get() == 1, "resumed " + c.resumptions.get() + " times");
                check(r.delivered ? r.closes.get() == 0 : r.closes.get() == 1, "response closed " + r.closes.get() + " times");
            };
            default: throw new IllegalArgumentException(name);
        }
    }

    public static void main(String[] a) {
        String name = a[0]; int inv = Integer.parseInt(a[1]);
        Runnable body = scenario(name);
        Cnt.reset();
        long t0 = System.nanoTime();
        String verdict;
        try {
            Lincheck.runConcurrentTest(inv, () -> { Cnt.inc(); body.run(); });
            verdict = "no failure";
        } catch (Throwable t) {
            String m = String.valueOf(t.getMessage());
            int i = m.indexOf("java.lang.AssertionError:");
            verdict = "FAILED: " + (i >= 0 ? m.substring(i + 26, Math.min(m.length(), m.indexOf('\n', i) < 0 ? m.length() : m.indexOf('\n', i))) : t.getClass().getSimpleName() + " " + m.substring(0, Math.min(200, m.length())).replace('\n', ' '));
        }
        System.out.printf("%s inv=%d ran=%d %.2fs %s%n", name, inv, Cnt.get(), (System.nanoTime() - t0) / 1e9, verdict);
    }
}
