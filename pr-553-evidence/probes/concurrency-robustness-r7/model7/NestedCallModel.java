// Exhaustive interleaving model of a nested pipeline's call I under asTransport(), bound to the outer call O whose region
// (O's transport execute) holds it (SD-15, SD-21, SD-26, SD-27, SD-29, SD-30, SD-32, SD-33, SD-45, SD-55). Two calls'
// per-call state (flags word, region field and table, hook field, leaf), I's sync driver with its one-slot mailbox and
// timed park, I's transport (the JDK's non-blocking stage, or OkHttp's blocking execute with its watchdog), I's Retry
// (one re-send, a backoff between), O's attempt and call deadlines passing on a clock. Every shared access is one atomic
// step; the explorer visits every interleaving (states deduplicated by content) and checks the rows at each step and at
// each quiescent state. Run: java NestedCallModel.java TEXT|FIXED [plant ...]
import java.util.*;

public final class NestedCallModel {
    static final int CANCELLED = 1, DEADLINE = 2, DONE = 4, ABORT = CANCELLED | DEADLINE;
    static final int TABLE = -1, FREE = -1;
    static final int H_EMPTY = 0, H_LIST = 1, H_ATT = 2, H_CALL = 3;
    static final int PENDING = 0, COMPLETED = 1, L_CANCELLED = 2, L_DEADLINE = 3, L_ATT = 4;
    // outcomes: value, IIOE (cancellation / interrupt), DeadlineExceededException, NetworkException of an attempt
    // deadline, another NetworkException, O re-sent by its Retry
    static final int R_VALUE = 0, R_CANCEL = 2, R_DEADLINE = 3, R_ATT = 4, R_NET = 5, R_RETRIED = 7, R_FAIL = 1;
    static final String[] RN = {"value", "stage-failure", "InterruptedIOException", "DeadlineExceededException",
            "attempt-deadline NetworkException", "NetworkException", "?", "O re-sent by its Retry"};
    static final int O = 0, I = 1;
    static final int TE = 0, TC = 1, TX = 2, TK = 3, TI = 4, NT = 5;
    static final String[] TN = {"engine", "canceller", "transport", "clock", "interrupter"};

    static int res(int kind, int resp) { return kind * 16 + resp; }
    static int kindOf(int r) { return r / 16; }
    static int respOf(int r) { return r % 16; }

    enum Variant { TEXT, FIXED }
    enum Plant {
        NO_REGISTRATION,       // FIXED reverted: the nested call is not registered with the outer call's cancellation
        CHILD_RETRIES_PAST,    // FIXED reverted: the child's Retry judges its give-up against its call deadline alone
        NESTED_CLEARS_FLAG,    // the inner driver clears the flag to park (SD-26's SyncDriver), restoring it after
        NO_ENGINE_CHECK,       // SD-33 reverted: no interrupt check when a blocking execute returns a response
        OWN_FLAGS_ONLY         // round 7's rule reverted: I's driver reads I's flags only, not O's, before cancelling I
    }

    static final class Cfg {
        String name; Variant v = Variant.TEXT; EnumSet<Plant> plants = EnumSet.noneOf(Plant.class);
        boolean async, okhttp, answers = true, canceller, interrupter, attDeadline, callDeadline;
        Cfg(String n) { name = n; }
        Cfg with(java.util.function.Consumer<Cfg> c) { c.accept(this); return this; }
        Cfg copyAs(Variant v, EnumSet<Plant> p) {
            Cfg c = new Cfg(name); c.v = v; c.plants = p.clone(); c.async = async; c.okhttp = okhttp; c.answers = answers;
            c.canceller = canceller; c.interrupter = interrupter; c.attDeadline = attDeadline; c.callDeadline = callDeadline;
            return c;
        }
        boolean has(Plant p) { return plants.contains(p); }
        boolean fixed() { return v == Variant.FIXED; }
    }

    static final class CallSt implements Cloneable {
        int flags, region, tLock = FREE, tThreads, tDelivered, tReadClear, hookKind, hookList, regs, leafField, leafState;
        int[] hookRuns = new int[3];
        CallSt copy() { try { CallSt c = (CallSt) super.clone(); c.hookRuns = hookRuns.clone(); return c; } catch (CloneNotSupportedException e) { throw new AssertionError(e); } }
        String key() { return flags + "," + region + "," + tLock + "," + tThreads + "," + tDelivered + "," + tReadClear + "," + hookKind + "," + hookList + "," + regs + "," + leafField + "," + leafState + Arrays.toString(hookRuns); }
    }

    static final class Trace { final Trace prev; final String step; Trace(Trace p, String s) { prev = p; step = s; }
        List<String> list() { ArrayList<String> l = new ArrayList<>(); for (Trace t = this; t != null; t = t.prev) l.add(t.step); Collections.reverse(l); return l; } }

    static final class World {
        Cfg cfg; CallSt[] c = {new CallSt(), new CallSt()}; boolean[] intr = new boolean[NT];
        boolean stageCreated, stageDone; int stageValue; boolean stageCb; // I's attempt-1 stage (JDK) or exchange (OkHttp)
        boolean headers, exchAborted, timedOut, lateClose;
        int[] closes = new int[3]; boolean[] created = new boolean[3], delivered = new boolean[3];
        int mailbox = -1, pendingRes = -1; Proc suspended; boolean inLeafWindow;
        boolean attPassed, callPassed, iInBackoff, iBackoffJudged, iInFlight, iStarted, iEnded, oEnded, iRetried;
        int iResult = -1, iHeld, oResult = -1, fut; boolean extCancel, oCancelledWhileI, callerInterrupted, callerIntrInLimit,
                foreign, foreignMustSurvive, sentinelRun, iRegistered, oRetryCallPassed, lastRefused, intrAtReturn;
        Th[] th = new Th[NT]; ArrayList<String[]> viol = new ArrayList<>(); Trace trace;

        World copy() {
            World w = new World(); w.cfg = cfg; w.c = new CallSt[]{c[0].copy(), c[1].copy()}; w.intr = intr.clone();
            w.stageCreated = stageCreated; w.stageDone = stageDone; w.stageValue = stageValue; w.stageCb = stageCb;
            w.headers = headers; w.exchAborted = exchAborted; w.timedOut = timedOut; w.lateClose = lateClose;
            w.closes = closes.clone(); w.created = created.clone(); w.delivered = delivered.clone();
            w.mailbox = mailbox; w.pendingRes = pendingRes; w.suspended = suspended == null ? null : suspended.copy();
            w.inLeafWindow = inLeafWindow; w.attPassed = attPassed; w.callPassed = callPassed; w.iInBackoff = iInBackoff;
            w.iBackoffJudged = iBackoffJudged; w.iInFlight = iInFlight; w.iStarted = iStarted; w.iEnded = iEnded;
            w.oEnded = oEnded; w.iRetried = iRetried; w.iResult = iResult; w.iHeld = iHeld; w.oResult = oResult; w.fut = fut;
            w.extCancel = extCancel; w.oCancelledWhileI = oCancelledWhileI; w.callerInterrupted = callerInterrupted;
            w.callerIntrInLimit = callerIntrInLimit; w.foreign = foreign; w.foreignMustSurvive = foreignMustSurvive;
            w.sentinelRun = sentinelRun; w.iRegistered = iRegistered; w.oRetryCallPassed = oRetryCallPassed; w.lastRefused = lastRefused; w.intrAtReturn = intrAtReturn;
            for (int i = 0; i < NT; i++) w.th[i] = th[i] == null ? null : th[i].copy();
            w.trace = trace; return w;
        }
        String key() {
            StringBuilder b = new StringBuilder(256);
            b.append(c[0].key()).append('|').append(c[1].key()).append('|').append(Arrays.toString(intr)).append(stageCreated)
             .append(stageDone).append(stageValue).append(stageCb).append(headers).append(exchAborted).append(timedOut).append(lateClose)
             .append(Arrays.toString(closes)).append(Arrays.toString(created)).append(Arrays.toString(delivered)).append(mailbox)
             .append(',').append(pendingRes).append(suspended == null ? "-" : suspended.key()).append(inLeafWindow).append(attPassed)
             .append(callPassed).append(iInBackoff).append(iBackoffJudged).append(iInFlight).append(iStarted).append(iEnded).append(oEnded)
             .append(iRetried).append(iResult).append(',').append(iHeld).append(',').append(oResult).append(',').append(fut)
             .append(extCancel).append(oCancelledWhileI).append(callerInterrupted).append(callerIntrInLimit).append(foreign)
             .append(foreignMustSurvive).append(sentinelRun).append(iRegistered).append(oRetryCallPassed).append(lastRefused).append(intrAtReturn);
            for (Th t : th) { b.append('#'); if (t != null) for (Proc p : t.st) b.append(p.key()).append('/'); }
            return b.toString();
        }
        void violate(String row, String msg) { viol.add(new String[]{row, msg}); }
        void close(int r, String who) {
            if (r == 0) return;
            closes[r]++;
            if (closes[r] > 1) violate("RESPONSE_ONCE", "response R" + r + " closed twice (" + who + ")");
            if (delivered[r]) violate("RESPONSE_ONCE", "delivered response R" + r + " closed by the SDK (" + who + ")");
        }
    }

    abstract static class Proc implements Cloneable {
        int pc;
        boolean enabled(World w, Th t) { return true; }
        int choices(World w, Th t) { return 1; }
        abstract void step(World w, Th t, int choice);
        Proc copy() { try { return (Proc) super.clone(); } catch (CloneNotSupportedException e) { throw new AssertionError(e); } }
        String key() { return getClass().getSimpleName() + pc + locals(); }
        String locals() { return ""; }
        String label() { return getClass().getSimpleName() + "@" + pc; }
    }
    static final class Th {
        final int tid; final ArrayList<Proc> st = new ArrayList<>(); Th(int tid) { this.tid = tid; }
        Th copy() { Th c = new Th(tid); for (Proc p : st) c.st.add(p.copy()); return c; }
        Proc top() { return st.isEmpty() ? null : st.get(st.size() - 1); }
        void push(Proc p) { st.add(p); } void pop() { st.remove(st.size() - 1); }
    }

    // ---------------------------------------------------------------- the shared protocol, per call
    /** Runs I's attempt-1 onAbort hook: the JDK hook cancels an incomplete native future (JDK 16+) or closes the body of
     *  the response it holds; OkHttp's cancels okCall. */
    static void runHook(World w, Th t, int ci, int h) {
        CallSt c = w.c[ci];
        c.hookRuns[h]++;
        if (c.hookRuns[h] > 1) w.violate("ABORT_FIRES_HOOKS", "call " + (ci == O ? "O" : "I") + "'s hook h" + h + " ran twice");
        if (c.tLock == t.tid) w.violate("NO_USER_CODE_UNDER_LOCK", "a hook ran under a region table's lock");
        if (ci != I || h != 1) return;
        if (w.cfg.okhttp) { w.exchAborted = true; return; }
        if (!w.stageDone) { w.stageDone = true; w.stageValue = 0; if (w.stageCb) { w.stageCb = false; t.push(new Win(I, COMPLETED, res(R_FAIL, 0), 0)); } }
    }

    static final class Register extends Proc {
        final int ci, h; Register(int ci, int h) { this.ci = ci; this.h = h; }
        String locals() { return ci + "," + h; }
        void step(World w, Th t, int x) {
            CallSt c = w.c[ci];
            if (pc == 0) { if (c.hookKind == H_CALL || c.hookKind == H_ATT) { pc = 1; runHook(w, t, ci, h); } else { c.hookList |= 1 << h; c.hookKind = H_LIST; t.pop(); } }
            else t.pop();
        }
    }

    /** The leaf's compare-and-set (SD-25 (3)); an attempt-deadline winner fires that attempt's hooks first (SD-27). */
    static final class Win extends Proc {
        final int ci, ns, r, late; int taken;
        Win(int ci, int ns, int r, int late) { this.ci = ci; this.ns = ns; this.r = r; this.late = late; }
        String locals() { return ci + "," + ns + "," + r + "," + late + "," + taken; }
        void step(World w, Th t, int x) {
            CallSt c = w.c[ci];
            switch (pc) {
                case 0 -> { if (c.leafState == PENDING) { c.leafState = ns; pc = ns == L_ATT ? 1 : 3; } else { w.close(late, "the leaf callback that lost"); t.pop(); } }
                case 1 -> { if (c.hookKind != H_CALL) { taken = c.hookKind == H_LIST ? c.hookList : 0; c.hookKind = H_ATT; c.hookList = 0; } pc = 2; }
                case 2 -> { if (taken == 0) pc = 3; else { int h = Integer.numberOfTrailingZeros(taken); taken &= taken - 1; runHook(w, t, ci, h); } }
                case 3 -> { // hand the resumption to I's driver: its one-slot mailbox
                    if (w.mailbox != -1) w.violate("ONE_RESUMPTION", "a second resumption handed to I's one-slot mailbox");
                    else if (w.suspended == null && !w.inLeafWindow) w.violate("ONE_RESUMPTION", "a resumption found no suspended continuation");
                    else if (w.suspended == null) { if (w.pendingRes != -1) w.violate("ONE_RESUMPTION", "two resumptions in the leaf window"); else w.pendingRes = r; }
                    else w.mailbox = r;
                    t.pop();
                }
            }
        }
    }

    /** Call.cancel on call ci (SD-27), on any thread; FIXED cascades to the registered nested call. */
    static final class Cancel extends Proc {
        final int ci, kind; int snap, taken, regs, u; boolean iWasInFlight;
        Cancel(int ci, int kind) { this.ci = ci; this.kind = kind; }
        String locals() { return ci + "," + kind + "," + snap + "," + taken + "," + regs + "," + u + "," + iWasInFlight; }
        boolean enabled(World w, Th t) { return pc != 2 || w.c[ci].tLock == FREE; }
        void step(World w, Th t, int x) {
            CallSt c = w.c[ci]; int bit = kind == R_CANCEL ? CANCELLED : DEADLINE;
            switch (pc) {
                case 0 -> {
                    if ((c.flags & DONE) != 0 || (c.flags & bit) != 0) { t.pop(); return; }
                    c.flags |= bit; pc = 1;
                    if (ci == O && w.iInFlight) { w.oCancelledWhileI = true; iWasInFlight = true; }
                }
                case 1 -> { if (c.region != TABLE) { c.tThreads = c.region > 0 ? 1 << (c.region - 1) : 0; c.region = TABLE; } pc = 2; }
                case 2 -> { c.tLock = t.tid; snap = c.tThreads & ~(1 << t.tid); regs = c.regs; pc = 3; }
                case 3 -> { if (snap == 0) { pc = 5; return; } u = Integer.numberOfTrailingZeros(snap); snap &= snap - 1; if (!w.intr[u]) { c.tReadClear |= 1 << u; pc = 4; } }
                case 4 -> { w.intr[u] = true; c.tDelivered |= 1 << u; pc = 3; }
                case 5 -> { c.tLock = FREE; pc = 6; }
                case 6 -> { pc = 7; if (regs != 0) { regs = 0; t.push(new Cancel(I, kind)); } } // the bound nested call, with this call's abort
                case 7 -> { if (c.hookKind != H_CALL) { taken = c.hookKind == H_LIST ? c.hookList : 0; c.hookKind = H_CALL; c.hookList = 0; } pc = 8; }
                case 8 -> { if (taken == 0) pc = 9; else { int h = Integer.numberOfTrailingZeros(taken); taken &= taken - 1; runHook(w, t, ci, h); } }
                case 9 -> { pc = 10; if (c.leafField != 0) t.push(new Win(ci, kind == R_CANCEL ? L_CANCELLED : L_DEADLINE, res(kind, 0), 0)); }
                case 10 -> { // TRUST-8: when the outer call's cancel returns, a nested call it found in flight is cancelled
                    // or has committed its result (once committed, cancelling it does nothing, SD-27)
                    if (iWasInFlight && (w.c[I].flags & (CANCELLED | DONE)) == 0)
                        w.violate("CHILD_CANCELLED", "O's cancel returned while I, in flight, was not cancelled (only its thread interrupted)");
                    t.pop();
                }
            }
        }
    }

    static boolean inside(CallSt c, int tid) { return c.region == tid + 1 || (c.region == TABLE && (c.tThreads & (1 << tid)) != 0); }

    /** Region entry for call ci: owner compare-and-set, else under the table's lock, refused on an aborted call. */
    static final class Enter extends Proc {
        final int ci; boolean refused; Enter(int ci) { this.ci = ci; }
        String locals() { return ci + "," + refused; }
        boolean enabled(World w, Th t) { return pc != 1 || w.c[ci].tLock == FREE; }
        void step(World w, Th t, int x) {
            CallSt c = w.c[ci]; int me = t.tid;
            switch (pc) {
                case 0 -> {
                    if (c.region == 0) { c.region = me + 1; t.pop(); }
                    else if (c.region == TABLE) pc = 1;
                    else { c.tThreads = 1 << (c.region - 1); c.region = TABLE; pc = 1; }
                }
                case 1 -> { if ((c.flags & ABORT) != 0) refused = true; else c.tThreads |= 1 << me; t.pop(); w.lastRefused = refused; }
            }
        }
    }

    /** Region exit for call ci: compare-and-set, else under the lock, clearing only an interrupt this call delivered. */
    static final class Leave extends Proc {
        final int ci; Leave(int ci) { this.ci = ci; }
        String locals() { return "" + ci; }
        boolean enabled(World w, Th t) { return pc != 1 || w.c[ci].tLock == FREE; }
        void step(World w, Th t, int x) {
            CallSt c = w.c[ci]; int me = t.tid, bit = 1 << me;
            if (pc == 0) { if (c.region == me + 1) { c.region = 0; t.pop(); } else pc = 1; return; }
            c.tThreads &= ~bit;
            if ((c.tDelivered & bit) != 0) { w.intr[me] = false; c.tDelivered &= ~bit; }
            c.tReadClear &= ~bit; t.pop();
        }
    }

    // ---------------------------------------------------------------- the outer call O: its transport is asTransport()
    static final class OuterEngine extends Proc {
        int held, cause = -1; boolean refused;
        String locals() { return held + "," + cause + "," + refused; }
        boolean enabled(World w, Th t) { return (pc != 3 && pc != 7) || w.c[O].tLock == FREE; }
        void step(World w, Th t, int x) {
            CallSt o = w.c[O];
            switch (pc) {
                case 0 -> { // checkBeforeSend
                    if ((o.flags & ABORT) != 0) { cause = R_CANCEL; pc = 20; }
                    else if (w.callPassed) { cause = R_DEADLINE; pc = 20; }
                    else if (w.attPassed) { cause = R_ATT; pc = 20; }
                    else pc = 1;
                }
                case 1 -> { pc = 2; t.push(new Enter(O)); } // asTransport().execute(request, O): a blocking region of O
                case 2 -> { refused = w.lastRefused; w.lastRefused = false; if (refused) { cause = R_CANCEL; pc = 20; } else pc = 3; }
                case 3 -> { // FIXED: the nested call registers with O's cancellation, as a bound side call does (SD-27)
                    w.iInFlight = true; w.iStarted = true;
                    if (w.cfg.fixed() && !w.cfg.has(Plant.NO_REGISTRATION)) {
                        if ((o.flags & ABORT) != 0) { w.iResult = R_CANCEL; w.iInFlight = false; w.iEnded = true; pc = 5; return; } // refused before sending
                        if (o.region != TABLE) { o.tThreads = o.region > 0 ? 1 << (o.region - 1) : 0; o.region = TABLE; }
                        o.regs = 1; w.iRegistered = true;
                    }
                    pc = 4;
                }
                case 4 -> { pc = 5; t.push(new InnerDriver()); }
                case 5 -> { // execute returned or threw; SD-33's engine check
                    w.iInFlight = false;
                    if (w.iResult == R_VALUE) {
                        held = w.iHeld; w.iHeld = 0;
                        if (w.intr[t.tid] && !w.cfg.has(Plant.NO_ENGINE_CHECK)) { w.close(held, "O's SD-33 check"); held = 0; cause = R_CANCEL; }
                    } else cause = w.iResult;
                    pc = 6;
                }
                case 6 -> pc = 7;
                case 7 -> { if (w.iRegistered) { o.regs = 0; w.iRegistered = false; } pc = 8; } // deregistered under O's lock
                case 8 -> { pc = 9; t.push(new Leave(O)); }
                case 9 -> { // O's outcome
                    if (held != 0) { // deliver: the done flag by compare-and-set, only while no abort is set
                        if ((o.flags & ABORT) == 0) { // the done flag set: complete the future, or close what it could not deliver
                            o.flags |= DONE; w.oResult = R_VALUE;
                            if (w.cfg.async && w.fut != 0) w.close(held, "O's complete lost to an external completion");
                            else { w.delivered[held] = true; if (w.cfg.async) w.fut = 1; }
                            held = 0; pc = 30;
                        }
                        else { w.close(held, "O finding an abort"); held = 0; cause = (o.flags & CANCELLED) != 0 ? R_CANCEL : R_DEADLINE; pc = 20; }
                        return;
                    }
                    pc = 20;
                }
                case 20 -> { // failure: O's Retry, then the commit
                    if (cause == R_ATT && (o.flags & ABORT) == 0 && !w.callPassed && !w.intr[t.tid]) { // re-sendable timeout
                        w.oResult = R_RETRIED; w.oRetryCallPassed = w.callPassed; o.flags |= DONE; if (w.cfg.async && w.fut == 0) w.fut = 1; pc = 30; return;
                    }
                    if ((o.flags & ABORT) == 0) o.flags |= DONE; else cause = (o.flags & CANCELLED) != 0 ? R_CANCEL : R_DEADLINE;
                    w.oResult = cause; if (w.cfg.async && w.fut == 0) w.fut = 2; pc = 30;
                }
                case 30 -> { w.oEnded = true; t.pop(); }
            }
        }
    }

    // ---------------------------------------------------------------- the nested call I: its sync driver and engine
    static final class InnerDriver extends Proc {
        boolean wasInt, heldIntr, expAtt, expCall;
        String locals() { return wasInt + "," + heldIntr + "," + expAtt + "," + expCall; }
        boolean enabled(World w, Th t) {
            if (pc == 2) return w.mailbox != -1 || w.intr[t.tid] || (w.attPassed && !expAtt) || (w.callPassed && !expCall);
            if (pc == 3) return w.mailbox != -1 || w.iEnded;
            return true;
        }
        int choices(World w, Th t) { return pc == 2 ? 3 : 1; }
        void step(World w, Th t, int x) {
            int me = t.tid; CallSt c = w.c[I];
            switch (pc) {
                case 0 -> { pc = 1; t.push(new InnerEngine()); }
                case 1 -> {
                    if (w.iEnded) { pc = 9; return; }
                    if (w.mailbox != -1) { int r = w.mailbox; w.mailbox = -1; resume(w, t, r); return; }
                    if (!w.intr[me]) { pc = 2; return; }
                    if (!w.cfg.fixed() || w.cfg.has(Plant.NESTED_CLEARS_FLAG)) { w.intr[me] = false; heldIntr = true; }
                    if (!w.cfg.fixed()) { wasInt = true; t.push(new Cancel(I, R_CANCEL)); pc = 3; return; } // SD-26 as written
                    boolean parentAborted = !w.cfg.has(Plant.OWN_FLAGS_ONLY) && (w.c[O].flags & ABORT) != 0;
                    if ((c.flags & ABORT) == 0 && !parentAborted && !wasInt) { wasInt = true; t.push(new Cancel(I, R_CANCEL)); return; }
                    pc = 3;
                }
                case 2 -> { // park: mailbox or interrupt (0), the timed expiry at the attempt (1) or the call deadline (2)
                    if (x == 0) { if (w.mailbox != -1 || w.intr[me]) pc = 1; }
                    else if (x == 1) { if (w.attPassed && !expAtt) { expAtt = true; pc = 1; if (c.leafField != 0) t.push(new Win(I, L_ATT, res(R_ATT, 0), 0)); } }
                    else if (w.callPassed && !expCall) { expCall = true; pc = 1; t.push(new Cancel(I, R_DEADLINE)); }
                }
                case 3 -> pc = 1;
                case 9 -> {
                    if (heldIntr) w.intr[me] = true;
                    if (!w.cfg.fixed() && wasInt) { if (w.iResult == R_VALUE) { w.close(w.iHeld, "I's driver throwing after an interrupt"); w.iHeld = 0; } w.iResult = R_CANCEL; }
                    t.pop();
                }
            }
        }
    }

    static void resume(World w, Th t, int r) {
        if (w.suspended == null) { w.violate("ONE_RESUMPTION", "a resumption found no suspended continuation"); return; }
        InnerEngine e = (InnerEngine) w.suspended; w.suspended = null; e.resumed = r; e.pc = e.resumePc; t.push(e);
    }

    static final class InnerEngine extends Proc {
        int attempt = 1, held, cause = -1, resumed = -1, resumePc; boolean refusedRegion;
        String locals() { return attempt + "," + held + "," + cause + "," + resumed + "," + resumePc; }
        boolean enabled(World w, Th t) {
            if (pc == 41) return w.headers || w.exchAborted; // OkHttp's execute: headers, okCall.cancel(), or its watchdog
            return true;
        }
        int abortCause(World w) { return (w.c[I].flags & CANCELLED) != 0 ? R_CANCEL : R_DEADLINE; }
        int classify(World w, Th t) { // SD-29: the call's flags first, then the interrupt, then the attempt deadline
            CallSt c = w.c[I];
            if ((c.flags & CANCELLED) != 0) return R_CANCEL;
            if ((c.flags & DEADLINE) != 0 || w.callPassed) return R_DEADLINE;
            if (w.intr[t.tid]) return R_CANCEL;
            if (w.timedOut || w.attPassed) return R_ATT;
            return R_NET;
        }
        void step(World w, Th t, int x) {
            CallSt c = w.c[I]; int me = t.tid;
            if (t.tid != TE) w.violate("PLUGIN_THREAD", "I's engine ran on the " + TN[t.tid] + " thread");
            switch (pc) {
                case 0 -> { // checkBeforeSend: I's flags, then its deadlines (O's call deadline; O's attempt deadline in force)
                    if ((c.flags & ABORT) != 0) { cause = abortCause(w); pc = 60; }
                    else if (w.callPassed) { cause = R_DEADLINE; pc = 60; }
                    else if (w.attPassed) { cause = R_ATT; pc = 60; }
                    else pc = attempt == 1 ? (w.cfg.okhttp ? 40 : 10) : 50;
                }
                // ---- JDK executeAsync: the stage, its hook once it exists, the leaf (SD-25 (6))
                case 10 -> { w.stageCreated = true; pc = 11; }
                case 11 -> { pc = 12; t.push(new Register(I, 1)); }
                case 12 -> { if (w.stageDone) { if (w.stageValue != 0) { held = w.stageValue; pc = 55; } else { cause = classify(w, t); pc = 60; } } else { w.inLeafWindow = true; pc = 13; } }
                case 13 -> { c.leafField = 1; pc = 14; }
                case 14 -> { pc = 15; if (w.stageDone) t.push(new Win(I, COMPLETED, w.stageValue != 0 ? res(R_VALUE, w.stageValue) : res(R_FAIL, 0), w.stageValue)); else w.stageCb = true; }
                case 15 -> {
                    if ((c.flags & ABORT) != 0 && c.leafState == PENDING) { c.leafState = abortCause(w) == R_CANCEL ? L_CANCELLED : L_DEADLINE; cause = abortCause(w); w.inLeafWindow = false; pc = 60; return; }
                    pc = 16;
                }
                case 16 -> {
                    w.inLeafWindow = false;
                    if (w.pendingRes != -1) { resumed = w.pendingRes; w.pendingRes = -1; pc = 17; return; }
                    resumePc = 17; w.suspended = this; t.pop();
                }
                case 17 -> { int k = kindOf(resumed); if (k == R_VALUE) { held = respOf(resumed); pc = 55; } else { cause = k == R_FAIL ? classify(w, t) : k; pc = 60; } }
                // ---- OkHttp execute in I's region: uninterruptible; ends on headers, okCall.cancel() or its watchdog
                case 40 -> { pc = 44; t.push(new Register(I, 1)); }
                case 44 -> { pc = 45; t.push(new Enter(I)); }
                case 45 -> { refusedRegion = w.lastRefused; w.lastRefused = false; if (refusedRegion) { cause = abortCause(w); pc = 60; } else { w.stageCreated = true; pc = 41; } }
                case 41 -> {
                    if (w.callerInterrupted && w.intr[me] && !w.callerIntrInLimit) w.intrAtReturn = true;
                    if (w.headers && !w.exchAborted) {
                        if (w.intr[me] && !w.cfg.has(Plant.NO_ENGINE_CHECK)) { w.close(1, "I's SD-33 check"); cause = classify(w, t); } else held = 1;
                    } else { if (w.headers) w.close(1, "execute failing after its abort"); cause = classify(w, t); }
                    pc = 42;
                }
                case 42 -> { pc = 43; t.push(new Leave(I)); }
                case 43 -> pc = held != 0 ? 55 : 60;
                // ---- attempt 2: its exchange answers at once
                case 50 -> { if (c.hookKind != H_CALL) { c.hookKind = H_EMPTY; c.hookList = 0; } pc = 51; } // the next attempt starts
                case 51 -> { pc = 52; t.push(new Register(I, 2)); }
                case 52 -> { w.created[2] = true; held = 2; pc = 55; }
                // ---- delivery to O: I's done flag by compare-and-set
                case 55 -> {
                    if ((c.flags & ABORT) == 0) { c.flags |= DONE; w.iInFlight = false; w.iResult = R_VALUE; w.iHeld = held; held = 0; pc = 70; }
                    else { w.close(held, "I finding an abort"); held = 0; cause = abortCause(w); pc = 60; }
                }
                // ---- failure: I's Retry (SD-55), one re-send
                case 60 -> {
                    boolean never = (c.flags & ABORT) != 0 || w.callPassed || w.intr[me];                       // rules 1 and 2
                    boolean pastParent = w.attPassed && (w.cfg.fixed() && !w.cfg.has(Plant.CHILD_RETRIES_PAST)); // FIXED rule 1
                    if (!never && !pastParent && (cause == R_ATT || cause == R_NET) && attempt == 1) {
                        if (w.attPassed) w.violate("ATTEMPT_BOUNDED", "I's Retry backs off to re-send after O's attempt deadline passed (CALL-4)");
                        w.iInBackoff = true; w.iBackoffJudged = w.cfg.fixed() && !w.cfg.has(Plant.CHILD_RETRIES_PAST); pc = 61; return;
                    }
                    if ((c.flags & ABORT) == 0) { c.flags |= DONE; w.iInFlight = false; } else cause = abortCause(w);
                    w.iResult = cause; pc = 70;
                }
                case 61 -> { pc = 62; t.push(new Enter(I)); } // the backoff: the clock's sleep inside a blocking region of I
                case 62 -> { // the sleep ends when its delay elapses (choice-free: a later step) or by the interrupt
                    if (w.lastRefused) { w.lastRefused = false; w.iInBackoff = false; cause = abortCause(w); pc = 60; return; }
                    pc = 63;
                }
                case 63 -> { // elapsed, or interrupted (InterruptedException; the flag restored, InterruptedIOException)
                    if (w.attPassed && w.iInBackoff && !w.iBackoffJudged) w.violate("ATTEMPT_BOUNDED", "I's backoff outlived O's attempt deadline (CALL-4)");
                    w.iInBackoff = false; w.iRetried = true;
                    pc = 64; if (w.intr[me]) cause = R_CANCEL; else cause = -1;
                }
                case 64 -> { pc = 65; t.push(new Leave(I)); }
                case 65 -> { if (cause == R_CANCEL) { cause = classify(w, t); attempt = 2; pc = 60; } else { attempt = 2; pc = 0; } }
                case 70 -> { w.iEnded = true; t.pop(); }
            }
        }
    }

    // ---------------------------------------------------------------- other actors
    static final class ExecLoop extends Proc { // async O: a pooled thread runs O, then a sentinel task
        boolean enabled(World w, Th t) { return pc == 0 || (w.oEnded && !w.sentinelRun); }
        void step(World w, Th t, int x) {
            if (pc == 0) { pc = 1; t.push(new OuterEngine()); return; }
            w.sentinelRun = true;
            if (w.intr[t.tid] && !w.foreign) w.violate("NO_STALE_INTERRUPT", "the pooled thread's next task sees an interrupt aimed at the finished call");
            if (!w.intr[t.tid] && w.foreignMustSurvive) w.violate("PRIOR_FLAG_SURVIVES", "an interrupt set before a cancel read it is gone after the region");
        }
    }
    static final class SyncCaller extends Proc { // sync O on the caller's thread
        void step(World w, Th t, int x) {
            if (pc == 0) { pc = 1; t.push(new OuterEngine()); return; }
            if (w.callerInterrupted && !w.callerIntrInLimit && !w.intr[t.tid]) w.violate("CALLER_FLAG", "an interrupted sync caller ends with its flag clear");
            if (!w.callerInterrupted && w.intr[t.tid]) w.violate("CALLER_FLAG", "a cancellation not from the caller left its flag set");
            if (w.intrAtReturn && w.oResult != R_CANCEL)
                w.violate("CALLER_FLAG", "a sync caller interrupted before the inner OkHttp execute returned gets " + RN[w.oResult] + " (PIPE-59)");
            if (w.callerInterrupted && w.oResult != R_CANCEL && w.oResult != R_VALUE && !w.callerIntrInLimit)
                w.violate("CALLER_FLAG", "an interrupted sync caller gets " + RN[w.oResult]);
            t.pop();
        }
    }
    static final class Canceller extends Proc { // O's future completed by its caller, or O's parent cancelled
        void step(World w, Th t, int x) {
            if (pc == 0) { if (w.cfg.async && w.fut != 0) { t.pop(); return; } if (w.cfg.async) w.fut = 3; w.extCancel = true; pc = 1; t.push(new Cancel(O, R_CANCEL)); }
            else t.pop();
        }
    }
    static final class Server extends Proc { // I's attempt-1 exchange answers
        boolean enabled(World w, Th t) { return w.stageCreated && (w.cfg.okhttp ? !w.headers && !w.exchAborted : !w.stageDone) || pc != 0; }
        void step(World w, Th t, int x) {
            if (pc == 1) { t.pop(); return; }
            w.created[1] = true;
            if (w.cfg.okhttp) { w.headers = true; t.pop(); return; }
            w.stageDone = true; w.stageValue = 1; pc = 1;
            if (w.stageCb) { w.stageCb = false; t.push(new Win(I, COMPLETED, res(R_VALUE, 1), 1)); }
        }
    }
    static final class Clock extends Proc { // O's attempt deadline passes, then its call deadline; OkHttp's watchdog
        boolean enabled(World w, Th t) {
            boolean att = w.cfg.attDeadline && !w.attPassed && !(w.iInBackoff && w.iBackoffJudged);
            boolean call = w.cfg.callDeadline && !w.callPassed && (w.attPassed || !w.cfg.attDeadline) && !w.iInBackoff;
            boolean dog = w.cfg.okhttp && w.stageCreated && !w.headers && !w.exchAborted && (w.attPassed || w.callPassed);
            return att || call || dog;
        }
        int choices(World w, Th t) { return 3; }
        void step(World w, Th t, int x) {
            if (x == 0 && w.cfg.attDeadline && !w.attPassed && !(w.iInBackoff && w.iBackoffJudged)) w.attPassed = true;
            else if (x == 1 && w.cfg.callDeadline && !w.callPassed && (w.attPassed || !w.cfg.attDeadline) && !w.iInBackoff) w.callPassed = true;
            else if (x == 2 && w.cfg.okhttp && w.stageCreated && !w.headers && !w.exchAborted && (w.attPassed || w.callPassed)) { w.timedOut = true; w.exchAborted = true; }
            else w.violate("MODEL", "no-op clock step"); // filtered below
        }
    }
    static final class Interrupter extends Proc {
        boolean enabled(World w, Th t) { return !w.oEnded; }
        void step(World w, Th t, int x) {
            boolean in = inside(w.c[O], TE) || inside(w.c[I], TE);
            boolean readByCancel = ((w.c[O].tReadClear | w.c[O].tDelivered | w.c[I].tReadClear | w.c[I].tDelivered) & 1) != 0;
            w.intr[TE] = true; w.extCancel = true;
            if (!w.cfg.async) { w.callerInterrupted = true; if (in && readByCancel) w.callerIntrInLimit = true; }
            else { w.foreign = true; w.foreignMustSurvive = !(in && readByCancel); }
            t.pop();
        }
    }

    // ---------------------------------------------------------------- explorer
    static World initial(Cfg cfg) {
        World w = new World(); w.cfg = cfg;
        for (int i = 0; i < NT; i++) w.th[i] = new Th(i);
        w.th[TE].push(cfg.async ? new ExecLoop() : new SyncCaller());
        if (cfg.canceller) w.th[TC].push(new Canceller());
        if (cfg.answers) w.th[TX].push(new Server());
        if (cfg.attDeadline || cfg.callDeadline) w.th[TK].push(new Clock());
        if (cfg.interrupter) w.th[TI].push(new Interrupter());
        return w;
    }

    static void finalChecks(World w) {
        if (!w.oEnded || (w.iStarted && !w.iEnded)) {
            StringBuilder b = new StringBuilder();
            for (Th t : w.th) if (t != null && !t.st.isEmpty()) b.append(TN[t.tid]).append(" at ").append(t.top().label()).append("; ");
            w.violate("CALL_ENDS", "no step is enabled and " + (w.oEnded ? "I" : "O") + " never ends (" + b + ")"); return;
        }
        if (w.cfg.async && w.fut == 0) w.violate("FUTURE_ONCE", "O's future never completes");
        for (int r = 1; r < 3; r++) if (w.created[r] && !w.delivered[r] && w.closes[r] == 0) w.violate("RESPONSE_ONCE", "response R" + r + " is never closed nor delivered");
        // TRUST-8, CALL-7: cancelling the outer call cancels the nested one, whose attempt's abort hook runs unless its
        // response arrived and was closed
        // CALL-7 for I: a cancelled nested call ran its attempt's onAbort hook, unless that attempt's response arrived and
        // was closed
        if ((w.c[I].flags & CANCELLED) != 0 && w.c[I].hookRuns[1] == 0 && (w.c[I].hookList & 2) != 0 && !(w.created[1] && w.closes[1] > 0))
            w.violate("ABORT_FIRES_HOOKS", "I was cancelled but its attempt's onAbort hook never ran");
        // CALL-5, CALL-6, SD-21: the error names the deadline that passed; an attempt deadline never ends a call with time left
        if (!w.extCancel) {
            if (w.oResult == R_CANCEL) w.violate("DEADLINE_NAMED", "O, which no one cancelled, ends with InterruptedIOException");
            if (w.oResult == R_DEADLINE && !w.callPassed) w.violate("DEADLINE_NAMED", "O ends with DeadlineExceededException before its call deadline passed");
            if (w.oResult == R_ATT && !w.callPassed) w.violate("DEADLINE_NAMED", "O's attempt deadline ended O, which had call time left, without a re-send");
        }
    }

    record Report(long states, Map<String, List<String>> traces, Map<String, String> msgs) {}

    static Report explore(Cfg cfg) {
        World init = initial(cfg);
        ArrayDeque<World> stack = new ArrayDeque<>(); HashSet<String> seen = new HashSet<>();
        Map<String, List<String>> traces = new TreeMap<>(); Map<String, String> msgs = new TreeMap<>();
        stack.push(init); seen.add(init.key()); long states = 0;
        while (!stack.isEmpty()) {
            World w = stack.pop(); states++; boolean any = false;
            for (int i = 0; i < NT; i++) {
                Th t = w.th[i]; if (t == null || t.st.isEmpty()) continue;
                Proc p = t.top(); if (!p.enabled(w, t)) continue;
                int n = p.choices(w, t);
                for (int c = 0; c < n; c++) {
                    World w2 = w.copy(); Th t2 = w2.th[i]; Proc p2 = t2.top();
                    w2.trace = new Trace(w.trace, TN[i] + ":" + p2.label() + (n > 1 ? "#" + c : ""));
                    p2.step(w2, t2, c);
                    if (w2.viol.size() == 1 && w2.viol.get(0)[0].equals("MODEL")) continue; // a choice that does nothing
                    any = true;
                    if (!w2.viol.isEmpty()) { record(w2, traces, msgs); continue; }
                    if (seen.add(w2.key())) stack.push(w2);
                }
            }
            if (!any) { finalChecks(w); if (!w.viol.isEmpty()) record(w, traces, msgs); }
        }
        return new Report(states, traces, msgs);
    }
    static void record(World w, Map<String, List<String>> traces, Map<String, String> msgs) {
        for (String[] v : w.viol) if (!v[0].equals("MODEL") && (!traces.containsKey(v[0]) || traces.get(v[0]).size() > (w.trace == null ? 0 : w.trace.list().size()))) {
            traces.put(v[0], w.trace == null ? List.of() : w.trace.list()); msgs.put(v[0], v[1]);
        }
    }

    static List<Cfg> scenarios() {
        List<Cfg> l = new ArrayList<>();
        for (boolean ok : new boolean[]{false, true}) {
            boolean o2 = ok; String tr = ok ? "OkHttp" : "JDK";
            l.add(new Cfg("async O cancelled, inner " + tr + " answers").with(c -> { c.async = true; c.okhttp = o2; c.canceller = true; }));
            l.add(new Cfg("async O cancelled, inner " + tr + " never answers").with(c -> { c.async = true; c.okhttp = o2; c.canceller = true; c.answers = false; }));
            l.add(new Cfg("sync O, attempt deadline, inner " + tr + " never answers").with(c -> { c.okhttp = o2; c.attDeadline = true; c.answers = false; }));
            l.add(new Cfg("sync O, attempt deadline, inner " + tr + " answers").with(c -> { c.okhttp = o2; c.attDeadline = true; }));
            l.add(new Cfg("sync O, both deadlines, inner " + tr + " never answers").with(c -> { c.okhttp = o2; c.attDeadline = true; c.callDeadline = true; c.answers = false; }));
            l.add(new Cfg("sync O, call deadline, inner " + tr + " answers").with(c -> { c.okhttp = o2; c.callDeadline = true; }));
            l.add(new Cfg("sync O, caller interrupt, inner " + tr + " answers").with(c -> { c.okhttp = o2; c.interrupter = true; }));
            l.add(new Cfg("sync O, parent cancel + attempt deadline, inner " + tr).with(c -> { c.okhttp = o2; c.canceller = true; c.attDeadline = true; }));
            l.add(new Cfg("async O, cancel + foreign interrupt, inner " + tr).with(c -> { c.async = true; c.okhttp = o2; c.canceller = true; c.interrupter = true; }));
        }
        return l;
    }

    public static void main(String[] args) {
        Variant v = Variant.valueOf(args.length > 0 ? args[0] : "TEXT");
        EnumSet<Plant> plants = EnumSet.noneOf(Plant.class);
        for (int i = 1; i < args.length; i++) plants.add(Plant.valueOf(args[i]));
        TreeMap<String, Integer> fails = new TreeMap<>(); long total = 0;
        for (Cfg base : scenarios()) {
            Cfg cfg = base.copyAs(v, plants); Report r = explore(cfg); total += r.states();
            System.out.printf("%-62s %9d states  %s%n", cfg.name, r.states(), r.msgs().isEmpty() ? "ok" : String.join(", ", r.msgs().keySet()));
            for (var e : r.msgs().entrySet()) {
                fails.merge(e.getKey(), 1, Integer::sum);
                System.out.println("    " + e.getKey() + ": " + e.getValue());
                System.out.println("      trace: " + String.join(" > ", r.traces().get(e.getKey())));
            }
        }
        System.out.println("variant " + v + " plants " + plants + ": " + total + " states; rows failing: " + (fails.isEmpty() ? "none" : fails));
    }
}
