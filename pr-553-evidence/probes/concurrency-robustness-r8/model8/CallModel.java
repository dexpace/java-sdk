// Exhaustive interleaving model of the per-call state protocol of the pipeline plugins system design (§6.2, SD-21,
// SD-25, SD-26, SD-27, SD-29, SD-30, SD-32, SD-33, SD-51). Every shared access is one atomic step; the explorer enumerates
// every interleaving of the actors' steps (depth-first, states deduplicated by their full content) and checks each row's
// invariant at every step and at every quiescent state. Run: java CallModel.java R4|TEXT|FIXED [plant ...]
// R4 = the design at e2bddca, TEXT = the design at 344b327, FIXED = 344b327 with this review's fixes.
import java.util.*;

public final class CallModel {
    // ---- the call's flags word (SD-27)
    static final int CANCELLED = 1, DEADLINE = 2, DONE = 4, ABORT = CANCELLED | DEADLINE;
    // ---- region field: 0 empty, t + 1 the owner thread, TABLE once published
    static final int TABLE = -1, FREE = -1;
    // ---- hook field (SD-27): empty, a list of hooks, the attempt's marker, the call's marker
    static final int H_EMPTY = 0, H_LIST = 1, H_ATT = 2, H_CALL = 3;
    // ---- leaf state (SD-25 (3))
    static final int PENDING = 0, COMPLETED = 1, L_CANCELLED = 2, L_DEADLINE = 3, L_ATT = 4;
    // ---- resumption / outcome kinds
    static final int R_VALUE = 0, R_FAIL = 1, R_CANCEL = 2, R_DEADLINE = 3, R_ATT = 4, R_REJECTED = 5, R_DOMAIN = 6;
    static final String[] RN = {"value", "stage-failure", "cancellation", "call-deadline", "attempt-deadline", "rejection",
            "a failure hook's domain exception"};
    // ---- future states
    static final int F_NONE = 0, F_VALUE = 1, F_FAIL = 2, F_EXT = 3;
    // ---- threads
    static final int TE = 0, TC = 1, TX = 2, TS = 3, TI = 4, TF = 5, NT = 6;
    static final String[] TN = {"engine", "canceller", "transport", "scheduler", "interrupter", "second"};

    static int res(int kind, int resp) { return kind * 16 + resp; }
    static int kindOf(int res) { return res / 16; }
    static int respOf(int res) { return res % 16; }

    enum Fam { LEAF, SYNC, REGION, HOOKS, FORKS, DELAY, SYNC_REGION, NESTED }

    /** The design at e2bddca (R4), at 344b327 (TEXT), or 344b327 with this review's fixes (FIXED). */
    enum Variant { R4, TEXT, FIXED }

    /** Round-2/round-3 fixes reverted one at a time: the control. */
    enum Plant {
        NO_RECHECK,                 // SD-25 (6): drop the re-read of the flags after the leaf records itself
        CHECK_THEN_WRITE,           // SD-27: delivery and abort each check the other's flag, then write their own
        HOOK_LIST_AND_FLAG,         // SD-27: hooks in a list beside an aborted flag instead of one CAS field
        EVERY_INTERRUPT_DELIVERED,  // SD-27: count every interrupt() as delivered
        SELF_INTERRUPT,             // SD-27: the cancel interrupts the thread running it too
        EXIT_WITHOUT_LOCK,          // SD-27: a thread whose exit CAS failed leaves without the table's lock
        NO_OWNER_CHECK,             // SD-27/SD-51: a fork registration checks the call but not the fork's owner
        TIMER_REJECT_NO_CALLBACK,   // SD-26: a leaf whose timer was rejected registers no completion callback
        NO_SELF_CHECK,              // fix: a leaf arming its timer after its race was decided leaves the timer armed
        RESUME_ON_COMPLETER,        // SD-25 (4): resume the continuation on the completing thread, not through the driver
        REJECT_DROPS,               // SD-26: a rejected resumption completes the future and is dropped
        HOOKS_UNDER_LOCK,           // SD-27: the cancel runs the hooks before releasing the table's lock
        NO_FLAG_RESTORE,            // SD-26: the sync driver does not restore the caller's interrupt flag
        DEADLINE_AS_CANCEL,         // SD-27: an abort by the call deadline also sets the cancelled flag
        NO_FUTURE_ON_REJECT,        // PIPE-57: the rejection unwind does not complete the returned future
        REREAD_BEFORE_REGISTER,     // this round's fix reverted: re-read and end at once before registering the callback
        REJECT_ENDS_AT_ONCE,        // this round's fix reverted: after a rejected schedule, Call.cancel, then end at once too
        DROP_ON_FAILURE,            // round 4's fix reverted: drop the hooks when their attempt fails
        ENGINE_INTERRUPT_NO_CANCEL, // round 5's fix reverted: the engine meets the sync caller's interrupt without cancelling
        NESTED_INTERRUPT_AS_CALLER, // round 5's fix reverted: a nested driver takes every interrupt as its caller's
        NESTED_CLEARS_FLAG,         // round 5's fix narrowed: the nested driver clears the flag to park, restoring it after
        NO_ENGINE_INTERRUPT_CHECK,  // SD-33 reverted: no interrupt check when a blocking execute returns a response
        REGION_CHECK_IGNORES_ABORT, // round 5's fix narrowed: the check at a region's end cancels an already aborted call too
        LATE_ATT_HOOKS,             // §10.9: fire a lost attempt's hooks after handing its resumption to the driver
        RESTORE_AFTER_ANY_CANCEL,   // §10.9: the sync driver restores the flag after any cancel
        REGISTER_NO_CANCEL_CHECK,   // §10.9: register a fork without checking whether the call was cancelled
        REGION_END_NO_CANCEL,       // round 5's fix reverted: an interceptor's region ends on an interrupted thread uncancelled
        SYNC_KEEPS_FLAG,            // round 7 (a variant, not a plant): the top-level SyncDriver keeps the flag as a nested
                                    // driver does: an interrupt cancels a call not yet aborted, then it waits unparked
        AQS_LOCK                    // the exit takes the table's lock with lock(): while it waits, AQS clears its flag
                                    // (Thread.interrupted() after each park) and restores it once it holds the lock
    }

    static final class Cfg {
        String name; Fam fam; Variant v = Variant.TEXT; EnumSet<Plant> plants = EnumSet.noneOf(Plant.class);
        boolean async = true, deadline, scheduler, schedRejects, execRejects, stageCompletes = true, canceller = true,
                interrupter, jdk16, interruptible, obtrude, secondThread, parentCancel, selfDeadline, hookAfterStage,
                remapHook, icptWait;
        Cfg(String name, Fam fam) { this.name = name; this.fam = fam; }
        Cfg with(java.util.function.Consumer<Cfg> c) { c.accept(this); return this; }
        Cfg copyAs(Variant v, EnumSet<Plant> p) {
            Cfg c = new Cfg(name, fam); c.v = v; c.plants = p.clone(); c.async = async; c.deadline = deadline;
            c.scheduler = scheduler; c.schedRejects = schedRejects; c.execRejects = execRejects;
            c.stageCompletes = stageCompletes; c.canceller = canceller; c.interrupter = interrupter; c.jdk16 = jdk16;
            c.interruptible = interruptible; c.obtrude = obtrude; c.secondThread = secondThread;
            c.parentCancel = parentCancel; c.selfDeadline = selfDeadline; c.hookAfterStage = hookAfterStage;
            c.remapHook = remapHook; c.icptWait = icptWait; return c;
        }
        boolean has(Plant p) { return plants.contains(p); }
        boolean fixed() { return v != Variant.R4; }   // round 4's fixes, in the text since 344b327
        boolean r5() { return v == Variant.FIXED; }     // this review's fixes
    }

    // =================================================================================================================
    // World
    // =================================================================================================================
    static final class Trace {
        final Trace prev; final String step; Trace(Trace p, String s) { prev = p; step = s; }
        List<String> list() { ArrayList<String> l = new ArrayList<>(); for (Trace t = this; t != null; t = t.prev) l.add(t.step); Collections.reverse(l); return l; }
    }

    static final class World {
        Cfg cfg;
        boolean[] intr = new boolean[NT];
        int flags, leafField, region, tLock = FREE, tThreads, tDelivered, tReadClear;
        int hookKind = H_EMPTY, hookList; int[] hookRuns = new int[3]; int hooksRegistered; boolean abortedFlagPlant;
        int[] leafState = new int[3], leafTimer = new int[3];
        int[] timerLeaf = new int[3]; boolean[] timerSched = new boolean[3], timerCanc = new boolean[3], timerFired = new boolean[3];
        boolean stageCreated, stageDone; int stageValue, stageCbs;
        boolean headers, lateClose;
        int[] closes = new int[4]; boolean[] created = new boolean[4], delivered = new boolean[4], exchAborted = new boolean[4];
        int fut, futResp, abortKinds; boolean extCompleted;
        Proc suspended; int pendingRes = -1; boolean pendingFromRejection; boolean engineDone; int result = -1; int attempt = 1;
        int[] queue = new int[4]; int qn; int mailbox = -1;
        boolean foreign, foreignMustSurvive, callerInterrupted;
        // forks: per fork id 1..3: state 0 none, 1 added, 2 refused, 3 finished; owner 0 = the call, 1 = interceptor
        int[] forkState = new int[4], forkOwner = new int[4]; boolean[] forkCancelled = new boolean[4];
        boolean[] ownerReturned = new boolean[2]; int tRegs;
        // round 5: which aborts came from outside the call's own drivers; the caller's interrupt before the commit; the
        // nested driver's report to its interceptor; which thread set the call-deadline flag
        int restoringRead; boolean extCancel, intrBeforeCommit, downDone, intrAtReturn, callerIntrInLimit; int restoring; int downResult = -1, downHeld, deadlineBy = -1;
        Th[] th = new Th[NT];
        ArrayList<String[]> viol = new ArrayList<>();
        Trace trace;

        World copy() {
            World w = new World();
            w.cfg = cfg; w.intr = intr.clone(); w.flags = flags; w.leafField = leafField; w.region = region; w.tLock = tLock;
            w.tThreads = tThreads; w.tDelivered = tDelivered; w.tReadClear = tReadClear; w.hookKind = hookKind;
            w.hookList = hookList; w.hookRuns = hookRuns.clone(); w.hooksRegistered = hooksRegistered;
            w.abortedFlagPlant = abortedFlagPlant; w.leafState = leafState.clone(); w.leafTimer = leafTimer.clone();
            w.timerLeaf = timerLeaf.clone(); w.timerSched = timerSched.clone(); w.timerCanc = timerCanc.clone();
            w.timerFired = timerFired.clone(); w.stageCreated = stageCreated; w.stageDone = stageDone;
            w.stageValue = stageValue; w.stageCbs = stageCbs; w.headers = headers; w.lateClose = lateClose; w.closes = closes.clone();
            w.created = created.clone(); w.delivered = delivered.clone(); w.exchAborted = exchAborted.clone();
            w.fut = fut; w.futResp = futResp; w.abortKinds = abortKinds; w.extCompleted = extCompleted;
            w.suspended = suspended == null ? null : suspended.copy(); w.pendingRes = pendingRes;
            w.pendingFromRejection = pendingFromRejection; w.engineDone = engineDone; w.result = result; w.attempt = attempt;
            w.queue = queue.clone(); w.qn = qn; w.mailbox = mailbox; w.foreign = foreign;
            w.foreignMustSurvive = foreignMustSurvive; w.callerInterrupted = callerInterrupted;
            w.forkState = forkState.clone(); w.forkOwner = forkOwner.clone(); w.forkCancelled = forkCancelled.clone();
            w.ownerReturned = ownerReturned.clone(); w.tRegs = tRegs;
            w.extCancel = extCancel; w.intrBeforeCommit = intrBeforeCommit; w.downDone = downDone; w.intrAtReturn = intrAtReturn; w.callerIntrInLimit = callerIntrInLimit; w.restoring = restoring; w.restoringRead = restoringRead;
            w.downResult = downResult; w.downHeld = downHeld; w.deadlineBy = deadlineBy;
            for (int i = 0; i < NT; i++) w.th[i] = th[i] == null ? null : th[i].copy();
            w.trace = trace;
            return w;
        }

        String key() {
            StringBuilder b = new StringBuilder(256);
            b.append(Arrays.toString(intr)).append(flags).append(',').append(leafField).append(',').append(region).append(',')
             .append(tLock).append(',').append(tThreads).append(',').append(tDelivered).append(',').append(tReadClear).append(',')
             .append(hookKind).append(',').append(hookList).append(Arrays.toString(hookRuns)).append(hooksRegistered)
             .append(abortedFlagPlant).append(Arrays.toString(leafState)).append(Arrays.toString(leafTimer))
             .append(Arrays.toString(timerLeaf)).append(Arrays.toString(timerSched)).append(Arrays.toString(timerCanc))
             .append(Arrays.toString(timerFired)).append(stageCreated).append(stageDone).append(stageValue).append(',')
             .append(stageCbs).append(headers).append(lateClose).append(Arrays.toString(closes)).append(Arrays.toString(created))
             .append(Arrays.toString(delivered)).append(Arrays.toString(exchAborted)).append(fut).append(',').append(futResp)
             .append(extCompleted).append(abortKinds).append('|').append(suspended == null ? "-" : suspended.key()).append('|').append(pendingRes)
             .append(pendingFromRejection).append(engineDone).append(result).append(',').append(attempt).append(',');
            for (int i = 0; i < qn; i++) b.append(queue[i]).append(';');
            b.append(mailbox).append(foreign).append(foreignMustSurvive).append(callerInterrupted)
             .append(Arrays.toString(forkState)).append(Arrays.toString(forkOwner)).append(Arrays.toString(forkCancelled))
             .append(Arrays.toString(ownerReturned)).append(tRegs).append(extCancel).append(intrBeforeCommit).append(intrAtReturn).append(callerIntrInLimit).append(restoring).append(',').append(restoringRead)
             .append(downDone).append(downResult).append(',').append(downHeld).append(',').append(deadlineBy);
            for (Th t : th) { b.append('#'); if (t != null) for (Proc p : t.st) b.append(p.key()).append('/'); }
            return b.toString();
        }

        void violate(String row, String msg) { viol.add(new String[]{row, msg}); }

        void close(int r, String who) {
            if (r == 0) return;
            closes[r]++;
            if (closes[r] > 1) violate("RESPONSE_ONCE", "response R" + r + " closed twice (" + who + ")");
            if (delivered[r]) violate("NO_ABORT_AFTER_DELIVERY", "delivered response R" + r + " closed by the SDK (" + who + ")");
        }

        void enqueue(int r) { queue[qn++] = r; }
    }

    // =================================================================================================================
    // Threads and procedures (a thread runs the procedure on top of its stack; a step is one atomic action)
    // =================================================================================================================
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
        final int tid; final ArrayList<Proc> st = new ArrayList<>();
        Th(int tid) { this.tid = tid; }
        Th copy() { Th c = new Th(tid); for (Proc p : st) c.st.add(p.copy()); return c; }
        Proc top() { return st.isEmpty() ? null : st.get(st.size() - 1); }
        void push(Proc p) { st.add(p); }
        void pop() { st.remove(st.size() - 1); }
    }

    /** Hands a resumption to the call's driver (SD-25 (4), SD-26). */
    static final class Handoff extends Proc {
        final int r; Handoff(int r) { this.r = r; }
        String locals() { return "" + r; }
        void step(World w, Th t, int c) {
            switch (pc) {
                case 0 -> {
                    if (w.cfg.has(Plant.RESUME_ON_COMPLETER) && t.tid != TE) { pc = 4; resume(w, t, r, false); return; }
                    if (!w.cfg.async || w.cfg.fam == Fam.NESTED) { // a sync driver's, or a nested driver's, mailbox
                        if (w.mailbox != -1) w.violate("ONE_RESUMPTION", "a second resumption (" + RN[kindOf(r)] + ") handed to the sync driver's one-slot mailbox");
                        else w.mailbox = r;
                        t.pop();
                    } else if (w.cfg.execRejects) pc = 1;
                    else { w.enqueue(r); t.pop(); }
                }
                // SD-26: the executor rejected the resumption: close the response it carried, cancel the call, and run
                // the resumption as that cancellation on the rejecting thread
                case 1 -> {
                    if (w.cfg.has(Plant.REJECT_DROPS)) { if (w.fut == F_NONE) w.fut = F_FAIL; t.pop(); return; }
                    if (kindOf(r) == R_VALUE) w.close(respOf(r), "rejected resumption on " + TN[t.tid]); pc = 2;
                }
                case 2 -> { pc = 3; w.extCancel = true; t.push(new Cancel(R_CANCEL)); }
                case 3 -> { pc = 4; resume(w, t, res(R_REJECTED, 0), true); }
                case 4 -> t.pop();
            }
        }
    }

    static void resume(World w, Th t, int r, boolean rejection) {
        if (w.suspended == null) {
            Engine e = findEngine(w);
            if (e != null && e.inLeafWindow && w.pendingRes == -1 && t.tid == e.carrier) {
                // a resumption handed over on the engine's own thread before the leaf returned COROUTINE_SUSPENDED: it
                // runs nested there (Kotlin resumes it inline); modelled as consumed when the leaf returns
                w.pendingRes = r; w.pendingFromRejection = rejection; return;
            }
            if (e != null && e.inLeafWindow && w.pendingRes == -1) {
                // another thread resumes the continuation while the leaf is still returning: legal; modelled as consumed
                // when the leaf returns (the leaf touches only its own state meanwhile)
                w.pendingRes = r; w.pendingFromRejection = rejection; return;
            }
            w.violate("ONE_RESUMPTION", "a resumption (" + RN[kindOf(r)] + ") on the " + TN[t.tid] + " thread found no suspended continuation: the continuation was already resumed or ended");
            return;
        }
        Engine e = (Engine) w.suspended; w.suspended = null; e.resumed = r; e.pc = e.resumePc; e.onRejection = rejection;
        e.carrier = t.tid; t.push(e);
    }

    static Engine findEngine(World w) { // the engine whose leaf is between its fast check and its suspension, if any
        for (Th t : w.th) if (t != null) for (int i = t.st.size() - 1; i >= 0; i--) if (t.st.get(i) instanceof Engine e && e.inLeafWindow) return e;
        return null;
    }

    /** The CAS on a leaf's state and what its winner does (SD-25 (3), (7); SD-27 for an attempt-deadline loss). */
    static final class Win extends Proc {
        final int leaf, newState, r, lateResp; int taken, idx; boolean lateHooks;
        Win(int leaf, int newState, int r, int lateResp) { this.leaf = leaf; this.newState = newState; this.r = r; this.lateResp = lateResp; }
        String locals() { return leaf + "," + newState + "," + r + "," + lateResp + "," + taken + "," + idx + "," + lateHooks; }
        void step(World w, Th t, int c) {
            switch (pc) {
                case 0 -> {
                    if (w.leafState[leaf] == PENDING) { w.leafState[leaf] = newState; pc = 1; }
                    else { w.close(lateResp, "leaf callback that lost the race, on " + TN[t.tid]); t.pop(); }
                }
                case 1 -> { // the winner clears the timer's field and cancels it
                    int tm = w.leafTimer[leaf];
                    if (tm != 0) { w.timerLeaf[tm] = 0; w.timerCanc[tm] = true; }
                    pc = newState == L_ATT && !w.cfg.has(Plant.LATE_ATT_HOOKS) ? 2 : 4;
                    lateHooks = newState == L_ATT && w.cfg.has(Plant.LATE_ATT_HOOKS);
                }
                case 2 -> { // an attempt-deadline loss fires that attempt's hooks before handing its resumption over
                    if (w.hookKind != H_CALL) { taken = w.hookKind == H_LIST ? w.hookList : 0; w.hookKind = H_ATT; w.hookList = 0; }
                    pc = 3;
                }
                case 3 -> { int h = Integer.numberOfTrailingZeros(taken); if (taken == 0) pc = lateHooks ? 6 : 4; else { taken &= taken - 1; runHook(w, t, h); } }
                case 4 -> { pc = 5; t.push(new Handoff(r)); }
                case 5 -> { if (lateHooks) pc = 2; else t.pop(); } // the plant: the hooks after the hand-off
                case 6 -> t.pop();
            }
        }
    }

    /** Runs one onAbort hook (the transport's: SD-30 okCall.cancel(), SD-32 the native future or its body stream). */
    static void runHook(World w, Th t, int h) {
        w.hookRuns[h]++;
        if (w.hookRuns[h] > 1) w.violate("ABORT_FIRES_HOOKS", "hook h" + h + " ran twice");
        if (w.tLock == t.tid) w.violate("NO_USER_CODE_UNDER_LOCK", "hook h" + h + " ran under the region table's lock");
        if (w.cfg.fam == Fam.HOOKS && h == 2 && (w.flags & ABORT) == 0)
            w.violate("ABORT_FIRES_HOOKS", "attempt 2's hook ran without a call abort (an attempt abort reached the next attempt)");
        int r = h; // attempt h's exchange and response
        if (w.cfg.fam == Fam.LEAF || w.cfg.fam == Fam.SYNC || w.cfg.fam == Fam.NESTED) {
            if (!w.stageDone) {
                if (w.cfg.jdk16) { // the hook cancels the incomplete native future: the stage fails, its callbacks run here
                    w.stageDone = true; w.stageValue = 0; int cbs = w.stageCbs; w.stageCbs = 0;
                    if ((cbs & 2) != 0) t.push(new Win(1, COMPLETED, res(R_FAIL, 0), 0));
                }
            } else if (w.stageValue != 0) {
                w.exchAborted[r] = true; // closes the body stream of the response the completed future holds
                if (w.delivered[r]) w.violate("NO_ABORT_AFTER_DELIVERY", "onAbort fired on the delivered response R" + r);
            }
        } else {
            w.exchAborted[r] = true;
            if (w.delivered[r]) w.violate("NO_ABORT_AFTER_DELIVERY", "onAbort fired on the delivered response R" + r);
        }
    }

    /** Registers attempt h's onAbort hook (SD-27's hook field): one CAS; under the plant, a flag read then a list add. */
    static final class Register extends Proc {
        final int h; Register(int h) { this.h = h; }
        String locals() { return "" + h; }
        void step(World w, Th t, int c) {
            if (pc == 0) {
                w.hooksRegistered |= 1 << h;
                if (w.cfg.has(Plant.HOOK_LIST_AND_FLAG)) { if (w.abortedFlagPlant) { pc = 2; runHook(w, t, h); } else pc = 1; return; }
                if (w.hookKind == H_CALL || w.hookKind == H_ATT) { pc = 2; runHook(w, t, h); } // a marker: run at once
                else { w.hookList |= 1 << h; w.hookKind = H_LIST; t.pop(); }
            } else if (pc == 1) { w.hookList |= 1 << h; w.hookKind = H_LIST; t.pop(); }
            else t.pop();
        }
    }

    /** Call.cancel (SD-27), on any thread. */
    static final class Cancel extends Proc {
        final int kind; int snap, taken, regs, u;
        Cancel(int kind) { this.kind = kind; }
        String locals() { return kind + "," + snap + "," + taken + "," + regs + "," + u; }
        boolean enabled(World w, Th t) { return pc != 2 || w.tLock == FREE; }
        void step(World w, Th t, int c) {
            int bit = kind == R_CANCEL || w.cfg.has(Plant.DEADLINE_AS_CANCEL) ? CANCELLED : DEADLINE;
            switch (pc) {
                case 0 -> { // set the flags: one CAS, only while done is not set
                    int v = w.flags;
                    if (w.cfg.has(Plant.CHECK_THEN_WRITE)) { if ((v & DONE) != 0 || (v & bit) != 0) t.pop(); else pc = 10; return; }
                    if ((v & DONE) != 0 || (v & bit) != 0) { t.pop(); return; }
                    w.flags = v | bit; w.abortKinds |= kind == R_CANCEL ? 1 : 2; pc = 1;
                    if (bit == DEADLINE) w.deadlineBy = t.tid;
                }
                case 10 -> { w.flags |= bit; w.abortKinds |= kind == R_CANCEL ? 1 : 2; pc = 1; } // plant: the write after the check
                case 1 -> { // publish the region table by CAS if the field is empty or an owner
                    if (w.region != TABLE) { w.tThreads = w.region > 0 ? 1 << (w.region - 1) : 0; w.region = TABLE; }
                    pc = 2;
                }
                case 2 -> { // take the lock; snapshot the threads inside (but this one) and the registrations
                    w.tLock = t.tid;
                    snap = w.tThreads & (w.cfg.has(Plant.SELF_INTERRUPT) ? ~0 : ~(1 << t.tid));
                    regs = w.tRegs; pc = 3;
                }
                case 3 -> { // read a snapshotted thread's flag
                    if (snap == 0) { pc = 5; return; }
                    u = Integer.numberOfTrailingZeros(snap); snap &= snap - 1;
                    if (u == t.tid && w.cfg.has(Plant.SELF_INTERRUPT)) { /* plant only */ }
                    if (!w.intr[u]) { w.tReadClear |= 1 << u; pc = 4; if ((w.restoring & (1 << u)) != 0) w.restoringRead |= 1 << u; }
                    else if (w.cfg.has(Plant.EVERY_INTERRUPT_DELIVERED)) { w.tDelivered |= 1 << u; }
                }
                case 4 -> { // found clear: interrupt it and record the delivery
                    if (u == t.tid) w.violate("NO_SELF_INTERRUPT", "the cancel interrupted the thread running it (" + TN[u] + ")");
                    w.intr[u] = true; w.tDelivered |= 1 << u; pc = 3;
                }
                case 5 -> { // release the lock
                    if (w.cfg.has(Plant.HOOKS_UNDER_LOCK) && taken == 0 && w.hookKind != H_CALL) {
                        taken = w.hookKind == H_LIST ? w.hookList : 0; w.hookKind = H_CALL; w.hookList = 0;
                        while (taken != 0) { int h = Integer.numberOfTrailingZeros(taken); taken &= taken - 1; runHook(w, t, h); }
                    }
                    w.tLock = FREE; pc = 6;
                }
                case 6 -> { // cancel each snapshotted fork and side call
                    if (regs == 0) { pc = 7; return; }
                    int f = Integer.numberOfTrailingZeros(regs); regs &= regs - 1; w.forkCancelled[f] = true;
                }
                case 7 -> { // fire the current attempt's hooks: swap in the call's marker
                    if (w.cfg.has(Plant.HOOK_LIST_AND_FLAG)) { w.abortedFlagPlant = true; pc = 11; return; }
                    if (w.hookKind != H_CALL) { taken = w.hookKind == H_LIST ? w.hookList : 0; w.hookKind = H_CALL; w.hookList = 0; }
                    pc = 8;
                }
                case 11 -> { taken = w.hookList; w.hookList = 0; w.hookKind = H_EMPTY; pc = 8; } // plant: then take the list
                case 8 -> { if (taken == 0) pc = 9; else { int h = Integer.numberOfTrailingZeros(taken); taken &= taken - 1; runHook(w, t, h); } }
                case 9 -> { // resume the suspended leaf through its CAS
                    if (w.cfg.fam == Fam.FORKS) for (int f = 1; f < 4; f++) if (w.forkState[f] == 1 && (w.tRegs & (1 << f)) != 0 && !w.forkCancelled[f])
                        w.violate("CHILDREN_CANCELLED", "fork F" + f + " of the cancelled call was not cancelled by its cascade");
                    int l = w.leafField; pc = 12;
                    if (l != 0) t.push(new Win(l, kind == R_CANCEL ? L_CANCELLED : L_DEADLINE, res(kind, 0), 0));
                }
                case 12 -> t.pop();
            }
        }
    }

    // =================================================================================================================
    // The engine: the call's coroutine. Common delivery and unwind (SD-27, SD-23, ASYNC-5).
    // =================================================================================================================
    abstract static class Engine extends Proc {
        int resumed = -1, resumePc, held, cause = -1, carrier = TE, taken; boolean onRejection, inLeafWindow;
        static final int DELIVER = 100, DELIVER2 = 101, COMPLETE = 102, UNWIND = 110, ATT_END = 111, ATT_END_RUN = 112, FAIL = 113, FINISH = 114;
        String locals() { return resumed + "," + resumePc + "," + held + "," + cause + "," + carrier + "," + taken + "," + onRejection + inLeafWindow; }
        final void step(World w, Th t, int c) {
            carrier = t.tid;
            if ((t.tid == TX || t.tid == TS || t.tid == TC) && !onRejection)
                w.violate("PLUGIN_THREAD", "engine code ran on the " + TN[t.tid] + " thread outside a rejection unwind");
            if (pc >= 100) common(w, t); else body(w, t, c);
        }
        abstract void body(World w, Th t, int c);
        int abortCause(World w) { return (w.flags & CANCELLED) != 0 ? R_CANCEL : R_DEADLINE; }
        void common(World w, Th t) {
            switch (pc) {
                case DELIVER -> {
                    int v = w.flags;
                    if (w.cfg.has(Plant.CHECK_THEN_WRITE)) {
                        if ((v & ABORT) != 0) { w.close(held, "engine finding an abort"); held = 0; cause = abortCause(w); pc = UNWIND; } else pc = DELIVER2;
                        return;
                    }
                    if ((v & ABORT) == 0) { w.flags = v | DONE; pc = COMPLETE; }
                    else { w.close(held, "engine finding an abort"); held = 0; cause = abortCause(w); pc = UNWIND; }
                }
                case DELIVER2 -> { w.flags |= DONE; pc = COMPLETE; }
                case COMPLETE -> {
                    if (w.cfg.async) {
                        if (w.fut == F_NONE) { w.fut = F_VALUE; w.futResp = held; w.delivered[held] = true; }
                        else w.close(held, "engine whose complete lost to an external completion");
                    } else w.delivered[held] = true;
                    if (w.delivered[held] && w.exchAborted[held]) w.violate("NO_ABORT_AFTER_DELIVERY", "delivered R" + held + " whose exchange an onAbort hook aborted");
                    held = 0; w.result = R_VALUE; pc = FINISH;
                }
                case UNWIND -> { if (held != 0) { w.close(held, "engine unwind"); held = 0; } pc = ATT_END; }
                case ATT_END -> { // TEXT: "hooks are dropped when their attempt fails"; FIXED: kept until the next attempt starts
                    if ((!w.cfg.fixed() || w.cfg.has(Plant.DROP_ON_FAILURE)) && w.hookKind == H_LIST && !w.cfg.has(Plant.HOOK_LIST_AND_FLAG)) { w.hookKind = H_EMPTY; w.hookList = 0; }
                    pc = FAIL;
                }
                case ATT_END_RUN -> { if (taken == 0) pc = FAIL; else { int h = Integer.numberOfTrailingZeros(taken); taken &= taken - 1; runHook(w, t, h); } }
                case FAIL -> {
                    // a CALL FailureHook mapping every IOException to a domain exception (SD-22's deciding input); an
                    // abort found by the engine's compare-and-set still ends the call with that abort (SD-22, SD-27)
                    if (w.cfg.remapHook && cause != R_REJECTED) cause = R_DOMAIN;
                    if (cause != R_REJECTED) { int v = w.flags; if ((v & ABORT) == 0) w.flags = v | DONE; else cause = abortCause(w); }
                    if (w.cfg.async && w.fut == F_NONE && !(cause == R_REJECTED && w.cfg.has(Plant.NO_FUTURE_ON_REJECT))) { w.fut = F_FAIL; }
                    w.result = cause; pc = FINISH;
                }
                case FINISH -> {
                    w.engineDone = true;
                    if (w.pendingRes != -1) w.violate("ONE_RESUMPTION", "the leaf ended at once while a resumption (" + RN[kindOf(w.pendingRes)] + ") was handed over for it: the continuation runs twice");
                    for (int tm = 1; tm < 3; tm++)
                        if (w.timerSched[tm] && !w.timerFired[tm] && (!w.timerCanc[tm] || w.timerLeaf[tm] != 0))
                            w.violate("TIMER_RELEASED", "the call ended with timer T" + tm + (w.timerCanc[tm] ? " cancelled" : " still scheduled") + " and holding its leaf (CALL-9: it pins the call until its delay elapses)");
                    t.pop();
                }
            }
        }
    }

    /**
     * awaitStage on a transport's stage, then delivery (SD-25 (2)-(7), SD-26, SD-27). TEXT: record, arm, re-read (end at
     * once), register, suspend. FIXED: record, arm, check own state, register, re-read (abort through the CAS), suspend.
     */
    static final class LeafEngine extends Engine {
        void body(World w, Th t, int c) {
            boolean timer = w.cfg.deadline && w.cfg.scheduler && w.cfg.async;
            switch (pc) {
                case 0 -> { if ((w.flags & ABORT) != 0) { cause = abortCause(w); pc = UNWIND; } else pc = 1; } // checkBeforeSend
                case 1 -> { // the transport registers its attempt's hook: before sending (a third-party transport), or,
                    // as the JDK transport's holds the native future, once sendAsync has returned it (SD-32)
                    if (w.cfg.hookAfterStage) { w.stageCreated = true; pc = 31; } else { pc = 2; t.push(new Register(1)); }
                }
                case 31 -> { pc = 3; t.push(new Register(1)); }
                case 2 -> { w.stageCreated = true; pc = 3; }   // sendAsync: the stage exists
                case 3 -> { // fast return
                    if (w.stageDone) { if (w.stageValue != 0) { held = w.stageValue; pc = DELIVER; } else { cause = R_FAIL; pc = UNWIND; } }
                    else { inLeafWindow = true; pc = 4; }
                }
                case 4 -> { w.leafField = 1; pc = 5; }        // record the leaf in the call
                case 5 -> {                                    // arm the deadline timer
                    if (!timer) { pc = w.cfg.fixed() && !w.cfg.has(Plant.REREAD_BEFORE_REGISTER) ? 8 : 7; return; }
                    w.timerLeaf[1] = 1; w.leafTimer[1] = 1;
                    if (w.cfg.schedRejects) { pc = 20; return; }
                    w.timerSched[1] = true; pc = w.cfg.fixed() ? 6 : 7;
                }
                case 30 -> { pc = 7; } // unused
                case 6 -> { // FIXED: the race may already be decided: then clear and cancel the timer here
                    if (w.leafState[1] != PENDING && !w.cfg.has(Plant.NO_SELF_CHECK)) { w.timerLeaf[1] = 0; w.timerCanc[1] = true; }
                    pc = w.cfg.has(Plant.REREAD_BEFORE_REGISTER) ? 7 : 8;
                }
                case 7 -> { // TEXT: re-read the flags, end at once when set (through the CAS), before registering
                    if (w.cfg.has(Plant.NO_RECHECK) || (w.flags & ABORT) == 0) { pc = 8; return; }
                    int k = abortCause(w);
                    if (w.leafState[1] == PENDING) { w.leafState[1] = k == R_CANCEL ? L_CANCELLED : L_DEADLINE; cause = k; pc = 9; }
                    else pc = 8;
                }
                case 9 -> { // the leaf won its own CAS: clear and cancel its timer, end at once (TEXT: no callback registered)
                    int tm = w.leafTimer[1]; if (tm != 0) { w.timerLeaf[tm] = 0; w.timerCanc[tm] = true; }
                    inLeafWindow = false; pc = UNWIND;
                }
                case 8 -> { // register the completion callback (runs here if the stage completed meanwhile)
                    pc = w.cfg.fixed() ? 10 : 11;
                    if (w.stageDone) t.push(new Win(1, COMPLETED, w.stageValue != 0 ? res(R_VALUE, w.stageValue) : res(R_FAIL, 0), w.stageValue));
                    else w.stageCbs |= 2;
                }
                case 10 -> { // FIXED: re-read the flags after registering; an abort is tried through the same CAS, and its
                    // winner ends at once (the callback, registered, closes a late response as the loser)
                    if (w.cfg.has(Plant.NO_RECHECK) || (w.flags & ABORT) == 0) { pc = 11; return; }
                    int k = abortCause(w);
                    if (w.leafState[1] == PENDING) { w.leafState[1] = k == R_CANCEL ? L_CANCELLED : L_DEADLINE; cause = k; pc = 9; }
                    else pc = 11;
                }
                case 11 -> { // return COROUTINE_SUSPENDED
                    inLeafWindow = false;
                    if (w.pendingRes != -1) { resumed = w.pendingRes; onRejection = w.pendingFromRejection; w.pendingRes = -1; pc = 12; return; }
                    resumePc = 12; w.suspended = this; t.pop();
                }
                case 12 -> { // resumed
                    int k = kindOf(resumed);
                    if (k == R_VALUE) { held = respOf(resumed); pc = DELIVER; } else { cause = k; pc = UNWIND; }
                }
                // ---- the scheduler rejected the deadline timer (SD-26)
                case 20 -> { pc = w.cfg.fixed() && !w.cfg.has(Plant.REJECT_ENDS_AT_ONCE) ? (w.cfg.has(Plant.TIMER_REJECT_NO_CALLBACK) ? 11 : 8) : 21; w.extCancel = true; t.push(new Cancel(R_CANCEL)); }
                case 21 -> { // TEXT: "still registers its completion callback as the loser"
                    pc = 22;
                    if (w.cfg.has(Plant.TIMER_REJECT_NO_CALLBACK)) return;
                    if (w.stageDone) t.push(new Win(1, COMPLETED, w.stageValue != 0 ? res(R_VALUE, w.stageValue) : res(R_FAIL, 0), w.stageValue));
                    else w.stageCbs |= 2;
                }
                case 22 -> { inLeafWindow = false; cause = R_REJECTED; onRejection = true; pc = UNWIND; } // TEXT: "runs the resumption as that cancellation on the rejecting thread"
            }
        }
    }

    /** A blocking transport's execute inside a blocking region (SD-27 regions, SD-30 OkHttp, SD-32 JDK get()). */
    static final class RegionEngine extends Engine {
        boolean outerInterceptor, met, aqsSaved; int depth;
        String locals() { return super.locals() + "," + depth + "," + selfExpired + "," + met + "," + aqsSaved; }
        boolean enabled(World w, Th t) {
            if (pc == 1 || pc == 6 || pc == 14) return w.tLock == FREE;
            if (pc == 4) return w.exchAborted[1] || w.headers || (w.cfg.interruptible && w.intr[t.tid]) || (w.cfg.selfDeadline && !selfExpired);
            return true;
        }
        boolean selfExpired;
        int choices(World w, Th t) { return pc == 4 && w.cfg.selfDeadline && !selfExpired ? 2 : 1; }
        int classify(World w) { return (w.flags & CANCELLED) != 0 ? R_CANCEL : (w.flags & DEADLINE) != 0 ? R_DEADLINE : R_CANCEL; }
        void body(World w, Th t, int c) {
            int me = t.tid, bit = 1 << me;
            switch (pc) {
                case 0 -> { // enter the outermost region
                    if (w.region == 0) { w.region = me + 1; pc = 2; }
                    else if (w.region == TABLE) pc = 1;
                    else { w.tThreads = 1 << (w.region - 1); w.region = TABLE; pc = 1; } // a second thread publishes the table
                }
                case 1 -> { // under the lock: a cancelled call's region throws without blocking
                    if ((w.flags & ABORT) != 0) { cause = abortCause(w); pc = UNWIND; }
                    else { w.tThreads |= bit; pc = 2; }
                }
                case 2 -> { if ((w.flags & ABORT) != 0) { cause = abortCause(w); pc = 5; } else pc = 3; } // checkBeforeSend
                case 3 -> { pc = 4; w.stageCreated = true; t.push(new Register(1)); } // the request is sent
                case 4 -> { // execute returns: headers, the native abort, or (JDK get()) an interrupt
                    if (c == 1 && w.cfg.selfDeadline && !selfExpired) { // this thread detects the call deadline itself (a nested
                        selfExpired = true; t.push(new Cancel(R_DEADLINE)); return; // driver's timed park, SD-21's blocking await)
                    }
                    if (!(w.exchAborted[1] || w.headers || (w.cfg.interruptible && w.intr[me]))) return; // not woken
                    if (w.callerInterrupted && w.intr[me]) w.intrAtReturn = true;
                    if (w.headers && !w.exchAborted[1]) {
                        // execute returns a response (OkHttp ignores the interrupt; a JDK get() whose future completed
                        // returns its value whatever the flag): SD-33's engine check, for every transport
                        if (w.intr[me] && !w.cfg.has(Plant.NO_ENGINE_INTERRUPT_CHECK)) { w.close(1, "SD-33's check of a response returned on an interrupted thread"); cause = classify(w); met = true; }
                        else held = 1;
                    } else if (w.exchAborted[1]) {
                        if (w.headers) w.close(1, "execute failing after its abort");
                        cause = (w.flags & CANCELLED) != 0 ? R_CANCEL : (w.flags & DEADLINE) != 0 ? R_DEADLINE : R_FAIL;
                    } else { // InterruptedException clears the flag; TransportFailures.interrupted restores it; SD-32: the
                        cause = classify(w);   // JDK transport arms the late-arrival close and, on JDK 16+, cancels the native future
                        w.lateClose = true; if (w.cfg.jdk16) w.exchAborted[1] = true; met = true;
                        w.intr[me] = false; w.restoring |= bit; pc = 12; return; // get() threw: the JDK cleared the flag
                    }
                    pc = 8;
                }
                case 12 -> { w.intr[me] = true; w.restoring &= ~bit; pc = 8; } // TransportFailures.interrupted restores it
                case 8 -> { // FIXED (SD-33 since 344b327): the engine meeting an interrupt cancels the call as that thread's
                    pc = 5;   // interrupt, unless the call is already aborted (whose own cancel sent it)
                    if (met && w.cfg.r5() && !w.cfg.has(Plant.ENGINE_INTERRUPT_NO_CANCEL)
                            && ((w.flags & ABORT) == 0 || (w.cfg.has(Plant.REGION_CHECK_IGNORES_ABORT) && (w.flags & CANCELLED) == 0)))
                        t.push(new Cancel(R_CANCEL));
                }
                case 5 -> { // leave the outermost region
                    if (w.region == me + 1) { w.region = 0; pc = 7; }
                    else if (w.cfg.has(Plant.EXIT_WITHOUT_LOCK)) { leave(w, me); pc = 7; }
                    else pc = w.cfg.has(Plant.AQS_LOCK) ? 13 : 6;
                }
                case 6 -> { leave(w, me); pc = 7; }
                case 13 -> { // lock(): free, it is taken at once; held, the thread queues, and each park's Thread.interrupted()
                    if (w.tLock == FREE) { leave(w, me); pc = 7; return; } // clears the flag until the lock is acquired
                    if (w.intr[me]) { aqsSaved = true; w.intr[me] = false; } pc = 14;
                }
                case 14 -> { // acquired: AQS restores what it cleared (the cancel's interrupt, delivered meanwhile, as well)
                    if (aqsSaved) { w.intr[me] = true; aqsSaved = false; } leave(w, me); pc = 7;
                }
                case 7 -> pc = held != 0 ? DELIVER : UNWIND;
            }
        }
        static void leave(World w, int me) {
            int bit = 1 << me;
            w.tThreads &= ~bit;
            if ((w.tDelivered & bit) != 0) { w.intr[me] = false; w.tDelivered &= ~bit; }
            w.tReadClear &= ~bit;
            if ((w.restoringRead & bit) != 0) { // FIXED states this limit; TEXT's ASYNC-4 does not
                if (w.cfg.r5()) { w.foreignMustSurvive = false; w.callerIntrInLimit = true; }
                w.restoringRead &= ~bit;
            }
        }
    }

    /** Two attempts: attempt 1's leaf loses to the attempt deadline, attempt 2 delivers (SD-20, SD-21, SD-27). */
    static final class HookEngine extends Engine {
        void body(World w, Th t, int c) {
            switch (pc) {
                case 0 -> { if ((w.flags & ABORT) != 0) { cause = abortCause(w); pc = UNWIND; } else pc = 1; }
                case 1 -> { pc = 2; t.push(new Register(1)); }
                case 2 -> { w.stageCreated = true; pc = 3; }
                case 3 -> { if (w.stageDone) { held = 1; pc = DELIVER; } else pc = 4; }
                case 4 -> { w.leafField = 1; pc = 5; }
                case 5 -> { w.timerLeaf[1] = 1; w.leafTimer[1] = 1; w.timerSched[1] = true; pc = w.cfg.fixed() ? 6 : 7; }
                case 6 -> { if (w.leafState[1] != PENDING) { w.timerLeaf[1] = 0; w.timerCanc[1] = true; } pc = 8; }
                case 7 -> { // TEXT re-read
                    if ((w.flags & ABORT) == 0) { pc = 8; return; }
                    if (w.leafState[1] == PENDING) { w.leafState[1] = L_CANCELLED; w.timerLeaf[1] = 0; w.timerCanc[1] = true; cause = abortCause(w); pc = UNWIND; }
                    else pc = 8;
                }
                case 8 -> { pc = w.cfg.fixed() ? 9 : 10; if (w.stageDone) t.push(new Win(1, COMPLETED, res(R_VALUE, 1), 1)); else w.stageCbs |= 2; }
                case 9 -> { // FIXED re-read after registering
                    if ((w.flags & ABORT) != 0 && w.leafState[1] == PENDING) { w.leafState[1] = L_CANCELLED; w.timerLeaf[1] = 0; w.timerCanc[1] = true; cause = abortCause(w); pc = UNWIND; }
                    else pc = 10;
                }
                case 10 -> { resumePc = 11; w.suspended = this; t.pop(); }
                case 11 -> {
                    int k = kindOf(resumed);
                    if (k == R_VALUE) { held = respOf(resumed); pc = DELIVER; }
                    else if (k == R_ATT) pc = 20;
                    else { cause = k; pc = UNWIND; }
                }
                case 20 -> { // attempt 1 failed (retryable). TEXT: its hooks are dropped; FIXED: kept until the next attempt
                    if (!w.cfg.fixed() && w.hookKind == H_LIST) { w.hookKind = H_EMPTY; w.hookList = 0; }
                    pc = 22;
                }
                case 22 -> { // the next attempt starts. TEXT: clears the attempt's marker; FIXED: clears whatever is there but the call's marker
                    if (w.hookKind == H_ATT || (w.cfg.fixed() && w.hookKind == H_LIST)) { w.hookKind = H_EMPTY; w.hookList = 0; }
                    w.attempt = 2; pc = 23;
                }
                case 23 -> { if ((w.flags & ABORT) != 0) { cause = abortCause(w); pc = UNWIND; } else pc = 24; } // checkBeforeSend
                case 24 -> { pc = 25; t.push(new Register(2)); }
                case 25 -> { w.created[2] = true; held = 2; pc = DELIVER; } // attempt 2's stage is complete at once
            }
        }
    }

    /** delay(d) in async mode with a scheduler (SD-25 (8), §6.2.1): the backoff task completes the leaf (#247). */
    static final class DelayEngine extends Engine {
        void body(World w, Th t, int c) {
            boolean fx = w.cfg.fixed();
            switch (pc) {
                case 0 -> { if ((w.flags & ABORT) != 0) { cause = abortCause(w); pc = UNWIND; } else { inLeafWindow = true; pc = 1; } }
                case 1 -> { w.leafField = 1; pc = fx ? 3 : 2; } // record
                case 2 -> { // TEXT: re-read the flags before scheduling; end at once through the CAS
                    if ((w.flags & ABORT) != 0 && w.leafState[1] == PENDING) { w.leafState[1] = L_CANCELLED; cause = abortCause(w); inLeafWindow = false; pc = UNWIND; }
                    else pc = 3;
                }
                case 3 -> { // schedule the backoff task (it holds the leaf; the leaf holds its ScheduledFuture)
                    w.timerLeaf[2] = 1; w.leafTimer[1] = 2;
                    if (w.cfg.schedRejects) { pc = 20; return; }
                    w.timerSched[2] = true; pc = fx ? 4 : 6;
                }
                case 4 -> { if (w.leafState[1] != PENDING && !w.cfg.has(Plant.NO_SELF_CHECK)) { w.timerLeaf[2] = 0; w.timerCanc[2] = true; } pc = 5; }
                case 5 -> { // FIXED: re-read after scheduling; the winner ends at once and cancels its task
                    if (!w.cfg.has(Plant.NO_RECHECK) && (w.flags & ABORT) != 0 && w.leafState[1] == PENDING) {
                        w.leafState[1] = L_CANCELLED; w.timerLeaf[2] = 0; w.timerCanc[2] = true; cause = abortCause(w); inLeafWindow = false; pc = UNWIND;
                    } else pc = 6;
                }
                case 6 -> {
                    inLeafWindow = false;
                    if (w.pendingRes != -1) { resumed = w.pendingRes; onRejection = w.pendingFromRejection; w.pendingRes = -1; pc = 7; return; }
                    resumePc = 7; w.suspended = this; t.pop();
                }
                case 7 -> { int k = kindOf(resumed); if (k == R_VALUE) { w.created[2] = true; held = 2; pc = DELIVER; } else { cause = k; pc = UNWIND; } }
                case 20 -> { pc = fx ? 5 : 21; w.extCancel = true; t.push(new Cancel(R_CANCEL)); } // the scheduler rejected the backoff task
                case 21 -> { inLeafWindow = false; cause = R_REJECTED; onRejection = true; pc = UNWIND; } // TEXT: "handled the same way"
            }
        }
    }

    /**
     * A blocking interceptor's region on the engine's thread, whose `proceed` drives the downstream through a nested
     * SyncDriver (SD-24, SD-26); the nested driver's park lies within the interceptor's region (SD-27).
     */
    static final class InterceptorEngine extends Engine {
        boolean waited;
        String locals() { return super.locals() + "," + waited; }
        boolean enabled(World w, Th t) { return (pc != 1 && pc != 6) || w.tLock == FREE; }
        void body(World w, Th t, int c) {
            int me = t.tid, bit = 1 << me;
            switch (pc) {
                case 0 -> { // enter the interceptor's region
                    if (w.region == 0) { w.region = me + 1; pc = 2; }
                    else if (w.region == TABLE) pc = 1;
                    else { w.tThreads = 1 << (w.region - 1); w.region = TABLE; pc = 1; }
                }
                case 1 -> { if ((w.flags & ABORT) != 0) { cause = abortCause(w); pc = UNWIND; } else { w.tThreads |= bit; pc = 2; } }
                case 2 -> { // the interceptor's own wait (call.sleep) before proceed: ends elapsed, or by the interrupt
                    if (w.cfg.icptWait && !waited) {
                        waited = true;
                        if (w.intr[me]) { if (w.callerInterrupted) w.intrAtReturn = true; cause = (w.flags & CANCELLED) != 0 ? R_CANCEL : (w.flags & DEADLINE) != 0 ? R_DEADLINE : R_CANCEL; pc = 4; return; }
                    }
                    pc = 3; t.push(new NestedDriver(new DownEngine())); // chain.proceed()
                }
                case 3 -> { // proceed returned or threw: what the interceptor sees (CALL-6, CALL-7's conformance)
                    int k = w.downResult;
                    if (k != R_VALUE && (w.abortKinds & 2) != 0 && !w.extCancel && k != R_DEADLINE)
                        w.violate("DEADLINE_NAMED", "the interceptor's proceed, ended by the call deadline alone, threw " + RN[k] + " (CALL-6, CALL-7)");
                    if (k != R_VALUE && w.deadlineBy == me && !w.extCancel && w.intr[me])
                        w.violate("NO_SELF_INTERRUPT", "the interceptor sees its flag set after a call deadline its own thread detected (CALL-7)");
                    if (k == R_VALUE) held = w.downHeld; else cause = k;
                    w.downHeld = 0; pc = 4;
                }
                case 4 -> { // FIXED: a blocking region's end on an interrupted thread cancels a call not yet aborted
                    pc = 5;
                    if (w.cfg.r5() && !w.cfg.has(Plant.REGION_END_NO_CANCEL) && w.intr[me] && ((w.flags & ABORT) == 0 || (w.cfg.has(Plant.REGION_CHECK_IGNORES_ABORT) && (w.flags & CANCELLED) == 0)))
                        t.push(new Cancel(R_CANCEL));
                }
                case 5 -> {
                    if (w.region == me + 1) { w.region = 0; pc = 7; }
                    else if (w.cfg.has(Plant.EXIT_WITHOUT_LOCK)) { RegionEngine.leave(w, me); pc = 7; }
                    else pc = 6;
                }
                case 6 -> { RegionEngine.leave(w, me); pc = 7; }
                case 7 -> pc = held != 0 ? DELIVER : UNWIND;
            }
        }
    }

    /**
     * The downstream of an interceptor's proceed: awaitStage on a non-blocking transport's stage (the JDK transport's
     * order: its hook once the stage exists), reporting to the interceptor; the commit is the outer engine's.
     */
    static final class DownEngine extends Engine {
        void body(World w, Th t, int c) {
            boolean timer = w.cfg.deadline && w.cfg.scheduler && w.cfg.async;
            switch (pc) {
                case 0 -> { if ((w.flags & ABORT) != 0) { cause = abortCause(w); pc = 51; } else pc = 1; } // checkBeforeSend
                case 1 -> { w.stageCreated = true; pc = 2; }
                case 2 -> { pc = 3; t.push(new Register(1)); }
                case 3 -> {
                    if (w.stageDone) { if (w.stageValue != 0) { held = w.stageValue; pc = 50; } else { cause = R_FAIL; pc = 51; } }
                    else { inLeafWindow = true; pc = 4; }
                }
                case 4 -> { w.leafField = 1; pc = 5; }
                case 5 -> { if (!timer) { pc = 8; return; } w.timerLeaf[1] = 1; w.leafTimer[1] = 1; w.timerSched[1] = true; pc = 6; }
                case 6 -> { if (w.leafState[1] != PENDING) { w.timerLeaf[1] = 0; w.timerCanc[1] = true; } pc = 8; }
                case 8 -> {
                    pc = 10;
                    if (w.stageDone) t.push(new Win(1, COMPLETED, w.stageValue != 0 ? res(R_VALUE, w.stageValue) : res(R_FAIL, 0), w.stageValue));
                    else w.stageCbs |= 2;
                }
                case 10 -> {
                    if ((w.flags & ABORT) == 0) { pc = 11; return; }
                    int k = abortCause(w);
                    if (w.leafState[1] == PENDING) { w.leafState[1] = k == R_CANCEL ? L_CANCELLED : L_DEADLINE; cause = k; pc = 9; } else pc = 11;
                }
                case 9 -> { int tm = w.leafTimer[1]; if (tm != 0) { w.timerLeaf[tm] = 0; w.timerCanc[tm] = true; } inLeafWindow = false; pc = 51; }
                case 11 -> {
                    inLeafWindow = false;
                    if (w.pendingRes != -1) { resumed = w.pendingRes; onRejection = w.pendingFromRejection; w.pendingRes = -1; pc = 12; return; }
                    resumePc = 12; w.suspended = this; t.pop();
                }
                case 12 -> { int k = kindOf(resumed); if (k == R_VALUE) { held = respOf(resumed); pc = 50; } else { cause = k; pc = 51; } }
                case 50 -> { endCheck(w); w.downHeld = held; held = 0; w.downResult = R_VALUE; w.downDone = true; t.pop(); }
                case 51 -> { // a failure, classified by the call's flags first (SD-29)
                    endCheck(w);
                    if (cause == R_FAIL && (w.flags & ABORT) != 0) cause = abortCause(w);
                    w.downResult = cause; w.downDone = true; t.pop();
                }
            }
        }
        static void endCheck(World w) {
            if (w.pendingRes != -1) w.violate("ONE_RESUMPTION", "the downstream ended while a resumption (" + RN[kindOf(w.pendingRes)] + ") was handed over for it: the continuation runs twice");
        }
    }

    /**
     * The nested SyncDriver of chain.proceed (SD-24, SD-26). TEXT: on an interrupt it cancels the call, lets the
     * downstream unwind, restores the flag and throws InterruptedIOException, as SD-26 says of the SyncDriver. FIXED: an
     * interrupt it finds on a call already aborted is that abort's (the cancel interrupts the call's region threads, and
     * this park lies in the interceptor's region): it waits for the resumption the cancel hands it and restores the flag.
     */
    static final class NestedDriver extends Proc {
        final Engine start; boolean wasInt, heldIntr, expired;
        NestedDriver(Engine e) { start = e; }
        String locals() { return wasInt + "," + heldIntr + "," + expired; }
        boolean enabled(World w, Th t) {
            if (pc == 2) return w.mailbox != -1 || w.intr[t.tid] || (w.cfg.deadline && !expired);
            if (pc == 3) return w.mailbox != -1 || w.downDone; // FIXED: waits for its mailbox with the flag kept
            return true;
        }
        int choices(World w, Th t) { return pc == 2 ? 2 : 1; }
        boolean text(World w) { return !w.cfg.r5() || w.cfg.has(Plant.NESTED_INTERRUPT_AS_CALLER); }
        void step(World w, Th t, int c) {
            int me = t.tid;
            switch (pc) {
                case 0 -> { pc = 1; Engine e = (Engine) start.copy(); e.carrier = me; t.push(e); }
                case 1 -> {
                    if (w.downDone) { pc = 9; return; }
                    if (w.mailbox != -1) { int r = w.mailbox; w.mailbox = -1; resume(w, t, r, false); return; }
                    if (!w.intr[me]) { pc = 2; return; }
                    if (text(w)) { // SD-26 as written: clear, cancel the call, unwind, restore, throw InterruptedIOException
                        w.intr[me] = false; wasInt = true; t.push(new Cancel(R_CANCEL)); return;
                    }
                    if (w.cfg.has(Plant.NESTED_CLEARS_FLAG)) { w.intr[me] = false; heldIntr = true; }
                    // FIXED: an interrupt on a call not yet aborted is the caller's (or a foreign one): cancel the call;
                    // on a call already aborted it is the abort's. Either way wait for the mailbox, the flag kept.
                    if ((w.flags & ABORT) == 0 && !wasInt) { wasInt = true; t.push(new Cancel(R_CANCEL)); return; }
                    pc = 3;
                }
                case 2 -> { // park: woken by its mailbox or an interrupt (choice 0), or by its timed expiry (choice 1)
                    if (c == 0) { if (w.mailbox != -1 || w.intr[me]) pc = 1; }
                    else if (w.cfg.deadline && !expired) { expired = true; pc = 1; t.push(new Cancel(R_DEADLINE)); }
                }
                case 3 -> pc = 1;
                case 9 -> {
                    if (text(w)) {
                        if (wasInt) w.intr[me] = true; // restore the flag and throw InterruptedIOException
                        if (wasInt) {
                            if (w.downResult == R_VALUE) { w.close(w.downHeld, "nested driver throwing after an interrupt"); w.downHeld = 0; }
                            w.downResult = R_CANCEL;
                        }
                    } else if (heldIntr) w.intr[me] = true; // the plant's restore
                    t.pop();
                }
            }
        }
    }

    /** A second thread in a region of the call (a fork's task), publishing the region table over the owner (SD-27). */
    static final class SecondRegion extends Proc {
        boolean enabled(World w, Th t) { return (pc != 1 && pc != 4) || w.tLock == FREE; }
        void step(World w, Th t, int c) {
            int me = t.tid, bit = 1 << me;
            switch (pc) {
                case 0 -> {
                    if (w.region == 0) { w.region = me + 1; pc = 2; }
                    else if (w.region == TABLE) pc = 1;
                    else { w.tThreads = 1 << (w.region - 1); w.region = TABLE; pc = 1; }
                }
                case 1 -> { if ((w.flags & ABORT) != 0) pc = 5; else { w.tThreads |= bit; pc = 2; } }
                case 2 -> pc = 3; // blocks briefly (its own work)
                case 3 -> { if (w.region == me + 1) { w.region = 0; pc = 5; } else pc = 4; }
                case 4 -> { RegionEngine.leave(w, me); pc = 5; }
                case 5 -> { // the fork thread's next task
                    if (w.intr[me]) w.violate("NO_STALE_INTERRUPT", "the second thread's next task sees an interrupt aimed at the call");
                    t.pop();
                }
            }
        }
    }

    // =================================================================================================================
    // Other actors
    // =================================================================================================================
    /** The async driver's executor: a one-thread pool that starts the call, then runs each resumption; then a sentinel. */
    static final class ExecLoop extends Proc {
        final Engine start; boolean sentinelRun;
        ExecLoop(Engine e) { start = e; }
        Proc copy() { ExecLoop c = (ExecLoop) super.copy(); return c; }
        String locals() { return "" + sentinelRun; }
        boolean enabled(World w, Th t) {
            if (pc == 0) return true;
            return w.qn > 0 || (w.engineDone && (w.cfg.fam == Fam.REGION || w.cfg.fam == Fam.NESTED) && !sentinelRun);
        }
        void step(World w, Th t, int c) {
            if (pc == 0) { pc = 1; Engine e = (Engine) start.copy(); e.carrier = t.tid; t.push(e); return; }
            if (w.qn > 0) {
                int r = w.queue[0]; System.arraycopy(w.queue, 1, w.queue, 0, 3); w.qn--; w.queue[w.qn] = 0;
                resume(w, t, r, false); return;
            }
            sentinelRun = true; // the pooled thread's next task
            if (w.intr[t.tid] && !w.foreign) w.violate("NO_STALE_INTERRUPT", "the pooled thread's next task sees an interrupt aimed at the finished call");
            if (!w.intr[t.tid] && w.foreignMustSurvive) w.violate("PRIOR_FLAG_SURVIVES", "an interrupt set before the cancel reached the thread is gone after the region");
        }
    }

    /** The sync driver (SD-26): runs the coroutine, parks on a one-slot mailbox, handles an interrupt and its deadline. */
    static final class SyncDriver extends Proc {
        final Engine start; boolean wasInt, expired;
        SyncDriver(Engine e) { start = e; }
        String locals() { return wasInt + "," + expired; }
        boolean enabled(World w, Th t) {
            if (pc == 2) return w.mailbox != -1 || w.intr[t.tid] || (w.cfg.deadline && !expired);
            if (pc == 3) return w.mailbox != -1 || w.engineDone; // SYNC_KEEPS_FLAG: waits unparked, the flag kept
            return true;
        }
        int choices(World w, Th t) { return pc == 2 ? 2 : 1; }
        void step(World w, Th t, int c) {
            switch (pc) {
                case 0 -> { pc = 1; Engine e = (Engine) start.copy(); t.push(e); }
                case 3 -> pc = 1;
                case 1 -> {
                    if (w.engineDone) { pc = 9; return; }
                    if (w.mailbox != -1) { int r = w.mailbox; w.mailbox = -1; resume(w, t, r, false); return; }
                    if (w.intr[t.tid] && w.cfg.has(Plant.SYNC_KEEPS_FLAG)) {
                        if ((w.flags & ABORT) == 0 && !wasInt) { wasInt = true; t.push(new Cancel(R_CANCEL)); return; }
                        pc = 3; return;
                    }
                    if (w.intr[t.tid]) { w.intr[t.tid] = false; wasInt = true; t.push(new Cancel(R_CANCEL)); return; }
                    pc = 2;
                }
                case 2 -> { // park: woken by the mailbox or an interrupt (choice 0), or by its timed expiry (choice 1)
                    if (c == 0) { if (w.mailbox != -1 || w.intr[t.tid]) pc = 1; }
                    else if (w.cfg.deadline && !expired) { expired = true; pc = 1; t.push(new Cancel(R_DEADLINE)); }
                }
                case 9 -> {
                    if (w.cfg.has(Plant.SYNC_KEEPS_FLAG)) { // kept, never cleared; the plants: clear it, or set it after any cancel
                        if (w.cfg.has(Plant.NO_FLAG_RESTORE)) w.intr[t.tid] = false;
                        if (w.cfg.has(Plant.RESTORE_AFTER_ANY_CANCEL) && (w.flags & CANCELLED) != 0) w.intr[t.tid] = true;
                    } else
                    if ((wasInt || (w.cfg.has(Plant.RESTORE_AFTER_ANY_CANCEL) && (w.flags & CANCELLED) != 0)) && !w.cfg.has(Plant.NO_FLAG_RESTORE)) w.intr[t.tid] = true; // restore the caller's flag
                    if (w.callerInterrupted && !w.callerIntrInLimit && !w.intr[t.tid]) w.violate("CALLER_FLAG", "an interrupted sync caller ends with its flag clear");
                    if (!w.callerInterrupted && w.intr[t.tid]) w.violate("CALLER_FLAG", "a cancellation not from the caller's interrupt left its flag set");
                    if (wasInt && w.result != R_VALUE && w.result != R_CANCEL) w.violate("CALLER_FLAG", "an interrupted sync caller gets " + RN[w.result] + ", not InterruptedIOException");
                    if (w.intrAtReturn && w.result != R_CANCEL) w.violate("CALLER_FLAG", "a sync caller interrupted before its transport returned gets " + RN[w.result] + ", not InterruptedIOException (PIPE-59)");
                    if (w.intrBeforeCommit && w.result == R_DOMAIN) w.violate("CALLER_FLAG", "a failure hook replaced the interrupted sync caller's InterruptedIOException (PIPE-59, SD-22)");
                    // PROBE (round 8): the section 10.9 row and PIPE-59 as amended allow the deadline error to an interrupted sync
                    // caller only where the call deadline ended an uninterruptible execute first; report any other.
                    if (Boolean.getBoolean("probe.pipe59") && w.callerInterrupted && w.result == R_DEADLINE)
                        w.violate("PIPE59_ROW_TEXT", "an interrupted sync caller, parked on a stage (no execute), ends with the deadline error, flag " + w.intr[t.tid]);
                    t.pop();
                }
            }
        }
    }

    // choice-only actors written as small procs
    static final class Canceller extends Proc { // future.cancel/complete/obtrude, then Call.cancel; or a parent call's cancel
        void step(World w, Th t, int c) {
            switch (pc) {
                case 0 -> {
                    if (w.cfg.async && !w.cfg.parentCancel) {
                        if (w.fut == F_NONE || w.cfg.obtrude) { w.fut = F_EXT; w.extCompleted = true; pc = 1; } else t.pop();
                    } else pc = 1;
                }
                case 1 -> { pc = 2; w.extCancel = true; t.push(new Cancel(R_CANCEL)); }
                case 2 -> t.pop();
            }
        }
    }

    static final class Completer extends Proc { // the transport's stage completes, or (blocking) headers arrive
        boolean enabled(World w, Th t) {
            if (w.cfg.fam == Fam.REGION || w.cfg.fam == Fam.SYNC_REGION) return pc == 0 && w.stageCreated;
            return pc != 0 || (w.stageCreated && !w.stageDone);
        }
        void step(World w, Th t, int c) {
            if (w.cfg.fam == Fam.REGION || w.cfg.fam == Fam.SYNC_REGION) {
                if (!w.exchAborted[1]) { w.headers = true; w.created[1] = true; if (w.lateClose) w.close(1, "the JDK transport's late-arrival close"); }
                t.pop(); return;
            }
            switch (pc) {
                case 0 -> {
                    w.stageDone = true; w.stageValue = 1; w.created[1] = true; int cbs = w.stageCbs; w.stageCbs = 0; pc = 1;
                    if ((cbs & 2) != 0) t.push(new Win(1, COMPLETED, res(R_VALUE, 1), 1));
                }
                case 1 -> t.pop();
            }
        }
    }

    static final class SchedLoop extends Proc { // the scheduler's thread: runs a due, uncancelled timer
        boolean enabled(World w, Th t) { for (int i = 1; i < 3; i++) if (due(w, i)) return true; return false; }
        static boolean due(World w, int i) { return w.timerSched[i] && !w.timerCanc[i] && !w.timerFired[i]; }
        int choices(World w, Th t) { int n = 0; for (int i = 1; i < 3; i++) if (due(w, i)) n++; return n; }
        void step(World w, Th t, int c) {
            int n = 0;
            for (int i = 1; i < 3; i++) if (due(w, i)) { if (n++ == c) { w.timerFired[i] = true; t.push(new TimerRun(i)); return; } }
        }
    }

    static final class TimerRun extends Proc {
        final int tm; TimerRun(int tm) { this.tm = tm; }
        String locals() { return "" + tm; }
        void step(World w, Th t, int c) {
            switch (pc) {
                case 0 -> { int l = w.timerLeaf[tm]; if (l == 0) { t.pop(); return; } pc = 1; }
                case 1 -> {
                    pc = 2;
                    if (w.cfg.fam == Fam.DELAY) t.push(new Win(1, COMPLETED, res(R_VALUE, 0), 0)); // the backoff elapsed
                    else if (w.cfg.fam == Fam.HOOKS) t.push(new Win(1, L_ATT, res(R_ATT, 0), 0)); // the attempt deadline
                    else t.push(new Cancel(R_DEADLINE));                                       // the call deadline
                }
                case 2 -> t.pop();
            }
        }
    }

    static final class Interrupter extends Proc { // the caller's own interrupt (sync) or an executor's shutdownNow (async)
        boolean enabled(World w, Th t) { return !w.engineDone; }
        void step(World w, Th t, int c) {
            w.intr[TE] = true; w.extCancel = true;
            if (!w.cfg.async) {
                w.callerInterrupted = true; w.intrBeforeCommit = (w.flags & DONE) == 0;
                boolean inside = (w.tThreads & 1) != 0 || w.region == TE + 1;
                if (inside && ((w.tReadClear | w.tDelivered) & 1) != 0) w.callerIntrInLimit = true; // ASYNC-4's limit
            }
            else {
                w.foreign = true;
                boolean inside = (w.tThreads & 1) != 0 || w.region == TE + 1;
                // ASYNC-4: a flag set before the cancel reached the thread (or while no cancel touched it) survives
                w.foreignMustSurvive = !inside || (w.tReadClear & 1) == 0;
            }
            t.pop();
        }
    }

    // ---- forks and bound side calls (SD-27 registrations, SD-51 owners)
    static final class ForkMain extends Proc { // the main path: an interceptor forks, returns; then the call ends
        int snap;
        String locals() { return "" + snap; }
        boolean enabled(World w, Th t) { return (pc != 1 && pc != 3 && pc != 6) || w.tLock == FREE; }
        void step(World w, Th t, int c) {
            switch (pc) {
                case 0 -> { if (w.region != TABLE) { w.tThreads = w.region > 0 ? 1 << (w.region - 1) : 0; w.region = TABLE; } pc = 1; }
                case 1 -> { register(w, 1, 1); pc = 2; } // fork 1 owned by the interceptor
                case 2 -> pc = 3;
                case 3 -> { w.ownerReturned[1] = true; snap = owned(w, 1); pc = 4; } // the interceptor returns: mark, snapshot
                case 4 -> { if (snap == 0) { pc = 5; check(w, 1); return; } int f = Integer.numberOfTrailingZeros(snap); snap &= snap - 1; w.forkCancelled[f] = true; }
                case 5 -> pc = 6;
                case 6 -> { w.ownerReturned[0] = true; snap = owned(w, 0); pc = 7; } // the call ends
                case 7 -> { if (snap == 0) { pc = 8; check(w, 0); return; } int f = Integer.numberOfTrailingZeros(snap); snap &= snap - 1; w.forkCancelled[f] = true; }
                case 8 -> { w.engineDone = true; t.pop(); }
            }
        }
        static int owned(World w, int owner) { int s = 0; for (int f = 1; f < 4; f++) if (w.forkState[f] == 1 && w.forkOwner[f] == owner) s |= 1 << f; return s; }
        static void check(World w, int owner) {
            for (int f = 1; f < 4; f++) if (w.forkState[f] == 1 && w.forkOwner[f] == owner && !w.forkCancelled[f])
                w.violate("CHILDREN_CANCELLED", "fork F" + f + " of " + (owner == 1 ? "the interceptor" : "the call") + " runs on after its owner returned");
        }
    }

    static void register(World w, int f, int owner) {
        boolean refuse = ((w.flags & ABORT) != 0 && !w.cfg.has(Plant.REGISTER_NO_CANCEL_CHECK)) || w.ownerReturned[0] || (!w.cfg.has(Plant.NO_OWNER_CHECK) && w.ownerReturned[owner]);
        w.forkOwner[f] = owner;
        if (refuse) { w.forkState[f] = 2; return; }
        w.forkState[f] = 1; w.tRegs |= 1 << f;
        if (w.ownerReturned[owner] || w.ownerReturned[0]) w.violate("CHILDREN_CANCELLED", "fork F" + f + " registered after its owner returned: it runs unawaited");
        if ((w.flags & ABORT) != 0) w.violate("CHILDREN_CANCELLED", "fork F" + f + " registered on a cancelled call");
    }

    static final class ForkTask extends Proc { // fork 1's task: forks fork 2 (its parent's owner) and makes a bound side call
        boolean enabled(World w, Th t) { return pc == 0 ? w.forkState[1] == 1 : (pc == 3 || pc == 1 || pc == 5) ? w.tLock == FREE : true; }
        void step(World w, Th t, int c) {
            switch (pc) {
                case 0 -> pc = 1;
                case 1 -> { register(w, 2, w.forkOwner[1]); pc = 2; }
                case 2 -> pc = 3;
                case 3 -> { register(w, 3, 0); pc = 4; } // a bound side call, owned by the call
                case 4 -> pc = 5;
                case 5 -> { w.tRegs &= ~(1 << 1); if (!w.forkCancelled[1]) w.forkState[1] = 3; t.pop(); } // fork 1 finishes
            }
        }
    }

    // =================================================================================================================
    // Scenarios and the explorer
    // =================================================================================================================
    static World initial(Cfg cfg) {
        World w = new World(); w.cfg = cfg;
        for (int i = 0; i < NT; i++) w.th[i] = new Th(i);
        switch (cfg.fam) {
            case LEAF -> w.th[TE].push(new ExecLoop(new LeafEngine()));
            case SYNC -> w.th[TE].push(new SyncDriver(new LeafEngine()));
            case REGION -> w.th[TE].push(new ExecLoop(new RegionEngine()));
            case HOOKS -> w.th[TE].push(new ExecLoop(new HookEngine()));
            case FORKS -> { w.th[TE].push(new ForkMain()); w.th[TF].push(new ForkTask()); }
            case DELAY -> w.th[TE].push(new ExecLoop(new DelayEngine()));
            case SYNC_REGION -> w.th[TE].push(new SyncDriver(new RegionEngine()));
            case NESTED -> w.th[TE].push(cfg.async ? new ExecLoop(new InterceptorEngine()) : new SyncDriver(new InterceptorEngine()));
        }
        if (cfg.canceller) w.th[TC].push(new Canceller());
        if (cfg.fam != Fam.FORKS) {
            if (cfg.stageCompletes && cfg.fam != Fam.DELAY) w.th[TX].push(new Completer());
            if (cfg.scheduler || cfg.fam == Fam.HOOKS || cfg.fam == Fam.DELAY) w.th[TS].push(new SchedLoop());
        }
        if (cfg.interrupter) w.th[TI].push(new Interrupter());
        if (cfg.secondThread) w.th[TF].push(new SecondRegion());
        return w;
    }

    static void finalChecks(World w) {
        if (!w.engineDone) {
            StringBuilder b = new StringBuilder();
            for (Th t : w.th) if (t != null && !t.st.isEmpty()) b.append(TN[t.tid]).append(" at ").append(t.top().label()).append("; ");
            w.violate("CALL_ENDS", "no step is enabled and the call never ends (" + (w.suspended != null ? "its continuation stays suspended" : "") + "; " + b + ")");
            return;
        }
        if (w.cfg.fam == Fam.FORKS) return;
        for (int r = 1; r < 4; r++) {
            if (!w.created[r]) continue;
            if (w.delivered[r] && w.exchAborted[r]) w.violate("NO_ABORT_AFTER_DELIVERY", "onAbort aborted the delivered response R" + r);
            if (!w.delivered[r] && w.closes[r] == 0) w.violate("RESPONSE_ONCE", "response R" + r + " is never closed nor delivered");
        }
        if (w.cfg.async && w.fut == F_NONE) w.violate("FUTURE_ONCE", "the returned future never completes");
        if ((w.abortKinds & 2) != 0 && !w.extCancel && w.result == R_CANCEL)
            w.violate("DEADLINE_NAMED", "a call aborted only by its call deadline ends with the cancellation error");
        // ABORT_FIRES_HOOKS: an aborted call fires its current attempt's registered hook, unless that attempt's response
        // arrived and was closed (its exchange is released either way; ASYNC-3, CALL-7)
        int h = w.cfg.fam == Fam.HOOKS ? w.attempt : 1;
        boolean aborted = (w.flags & ABORT) != 0;
        if (aborted && (w.hooksRegistered & (1 << h)) != 0 && w.hookRuns[h] == 0 && !(w.created[h] && w.closes[h] > 0))
            w.violate("ABORT_FIRES_HOOKS", "the call was aborted but attempt " + h + "'s onAbort hook never ran and its exchange was never released");
        if (w.cfg.fam == Fam.HOOKS && w.attempt == 2 && w.hookRuns[1] != 1)
            w.violate("ABORT_FIRES_HOOKS", "attempt 1 lost to its deadline but its hook ran " + w.hookRuns[1] + " times");
    }

    record Report(Cfg cfg, long states, Map<String, List<String>> firstTrace, Map<String, String> firstMsg) {}

    static Report explore(Cfg cfg) {
        World init = initial(cfg);
        ArrayDeque<World> stack = new ArrayDeque<>();
        HashSet<String> seen = new HashSet<>();
        Map<String, List<String>> traces = new TreeMap<>(); Map<String, String> msgs = new TreeMap<>();
        stack.push(init); seen.add(init.key());
        long states = 0;
        while (!stack.isEmpty()) {
            World w = stack.pop(); states++;
            boolean any = false;
            for (int i = 0; i < NT; i++) {
                Th t = w.th[i]; if (t == null || t.st.isEmpty()) continue;
                Proc p = t.top(); if (!p.enabled(w, t)) continue;
                int n = p.choices(w, t);
                for (int c = 0; c < n; c++) {
                    any = true;
                    World w2 = w.copy(); Th t2 = w2.th[i]; Proc p2 = t2.top();
                    w2.trace = new Trace(w.trace, TN[i] + ":" + p2.label() + (n > 1 ? "#" + c : ""));
                    p2.step(w2, t2, c);
                    if (!w2.viol.isEmpty()) { record(w2, traces, msgs); continue; }
                    if (seen.add(w2.key())) stack.push(w2);
                }
            }
            if (!any) { finalChecks(w); if (!w.viol.isEmpty()) record(w, traces, msgs); }
        }
        return new Report(cfg, states, traces, msgs);
    }

    static void record(World w, Map<String, List<String>> traces, Map<String, String> msgs) {
        for (String[] v : w.viol) if (!traces.containsKey(v[0]) || traces.get(v[0]).size() > (w.trace == null ? 0 : w.trace.list().size())) {
            traces.put(v[0], w.trace == null ? List.of() : w.trace.list()); msgs.put(v[0], v[1]);
        }
    }

    // ---- the scenario grid
    static List<Cfg> scenarios() {
        List<Cfg> l = new ArrayList<>();
        // LEAF: async call on a one-thread executor awaiting a non-blocking transport's stage; the transport's hook
        // registered before sending, or once the stage exists (the JDK transport's, which holds the native future)
        for (boolean completes : new boolean[]{true, false})
            for (boolean jdk16 : new boolean[]{false, true})
                for (boolean deadline : new boolean[]{false, true})
                    for (boolean after : new boolean[]{false, true}) {
                        boolean c2 = completes, j2 = jdk16, d2 = deadline, a2 = after;
                        l.add(new Cfg("leaf completes=" + c2 + " jdk16=" + j2 + " deadline+scheduler=" + d2 + " hookAfterStage=" + a2, Fam.LEAF)
                                .with(c -> { c.stageCompletes = c2; c.jdk16 = j2; c.deadline = d2; c.scheduler = d2; c.hookAfterStage = a2; }));
                    }
        l.add(new Cfg("leaf deadline, no canceller", Fam.LEAF).with(c -> { c.canceller = false; c.deadline = true; c.scheduler = true; }));
        l.add(new Cfg("leaf obtrude", Fam.LEAF).with(c -> { c.obtrude = true; }));
        l.add(new Cfg("leaf scheduler rejects the timer", Fam.LEAF).with(c -> { c.deadline = true; c.scheduler = true; c.schedRejects = true; c.canceller = false; }));
        l.add(new Cfg("leaf scheduler rejects, canceller", Fam.LEAF).with(c -> { c.deadline = true; c.scheduler = true; c.schedRejects = true; }));
        l.add(new Cfg("leaf executor rejects resumptions", Fam.LEAF).with(c -> { c.execRejects = true; }));
        l.add(new Cfg("leaf executor rejects, no canceller", Fam.LEAF).with(c -> { c.execRejects = true; c.canceller = false; }));
        l.add(new Cfg("leaf executor rejects, deadline", Fam.LEAF).with(c -> { c.execRejects = true; c.deadline = true; c.scheduler = true; }));
        // SYNC: blocking caller parked on a non-blocking stage; its own interrupt, a parent's cancel, its deadline
        l.add(new Cfg("sync caller interrupt", Fam.SYNC).with(c -> { c.async = false; c.canceller = false; c.interrupter = true; }));
        l.add(new Cfg("sync caller interrupt + deadline", Fam.SYNC).with(c -> { c.async = false; c.canceller = false; c.interrupter = true; c.deadline = true; }));
        l.add(new Cfg("sync parent cancel + deadline", Fam.SYNC).with(c -> { c.async = false; c.parentCancel = true; c.deadline = true; }));
        l.add(new Cfg("sync parent cancel, stage never completes", Fam.SYNC).with(c -> { c.async = false; c.parentCancel = true; c.stageCompletes = false; }));
        // REGION: a pooled thread in a blocking transport's region, then a sentinel task on that thread
        for (boolean interruptible : new boolean[]{false, true})
            for (boolean foreign : new boolean[]{false, true}) {
                boolean i2 = interruptible, f2 = foreign;
                l.add(new Cfg("region " + (i2 ? "JDK get()" : "OkHttp execute") + (f2 ? " + foreign interrupt" : ""), Fam.REGION)
                        .with(c -> { c.interruptible = i2; c.interrupter = f2; }));
            }
        l.add(new Cfg("region OkHttp, self-detected call deadline", Fam.REGION).with(c -> { c.selfDeadline = true; c.canceller = false; }));
        l.add(new Cfg("region OkHttp, self-detected call deadline + cancel", Fam.REGION).with(c -> { c.selfDeadline = true; }));
        // HOOKS: attempt 1 loses to its attempt deadline; attempt 2 delivers; a cancel anywhere
        l.add(new Cfg("hooks two attempts", Fam.HOOKS).with(c -> { c.scheduler = true; c.deadline = true; c.stageCompletes = false; }));
        l.add(new Cfg("hooks two attempts, late attempt-1 response", Fam.HOOKS).with(c -> { c.scheduler = true; c.deadline = true; c.stageCompletes = true; }));
        l.add(new Cfg("region OkHttp + a second thread in a region", Fam.REGION).with(c -> { c.secondThread = true; }));
        l.add(new Cfg("region JDK get() + a second thread + foreign interrupt", Fam.REGION).with(c -> { c.secondThread = true; c.interruptible = true; c.interrupter = true; }));
        // DELAY: a backoff wait with a scheduler, cancelled anywhere; and its task rejected
        l.add(new Cfg("delay backoff", Fam.DELAY).with(c -> { c.scheduler = true; }));
        l.add(new Cfg("delay backoff, scheduler rejects", Fam.DELAY).with(c -> { c.scheduler = true; c.schedRejects = true; c.canceller = false; }));
        l.add(new Cfg("delay backoff, scheduler rejects, canceller", Fam.DELAY).with(c -> { c.scheduler = true; c.schedRejects = true; }));
        // FORKS: interceptor forks; the fork forks again and makes a bound side call; the interceptor returns; a cancel
        l.add(new Cfg("forks and side calls", Fam.FORKS).with(c -> { }));
        // SYNC_REGION (SD-33, PIPE-59): a sync caller's thread in a blocking transport's region; its own interrupt; a
        // parent's cancel; a CALL FailureHook mapping every IOException to a domain exception
        for (boolean interruptible : new boolean[]{false, true}) {
            boolean i2 = interruptible; String sh = i2 ? "JDK get()" : "OkHttp execute";
            l.add(new Cfg("sync region " + sh + ", caller interrupt, remapping hook", Fam.SYNC_REGION)
                    .with(c -> { c.async = false; c.interruptible = i2; c.interrupter = true; c.canceller = false; c.remapHook = true; }));
            l.add(new Cfg("sync region " + sh + ", caller interrupt + parent cancel", Fam.SYNC_REGION)
                    .with(c -> { c.async = false; c.interruptible = i2; c.interrupter = true; c.parentCancel = true; }));
            l.add(new Cfg("sync region " + sh + ", parent cancel, remapping hook", Fam.SYNC_REGION)
                    .with(c -> { c.async = false; c.interruptible = i2; c.parentCancel = true; c.remapHook = true; }));
        }
        // NESTED (SD-24, SD-26, SD-27): a blocking interceptor whose proceed parks a nested driver on a transport stage
        l.add(new Cfg("nested proceed async, scheduler deadline, stage never completes", Fam.NESTED)
                .with(c -> { c.deadline = true; c.scheduler = true; c.stageCompletes = false; c.canceller = false; }));
        l.add(new Cfg("nested proceed async, scheduler deadline, stage completes", Fam.NESTED)
                .with(c -> { c.deadline = true; c.scheduler = true; c.canceller = false; }));
        l.add(new Cfg("nested proceed async, scheduler deadline + cancel", Fam.NESTED)
                .with(c -> { c.deadline = true; c.scheduler = true; }));
        l.add(new Cfg("nested proceed async, deadline without scheduler + cancel", Fam.NESTED)
                .with(c -> { c.deadline = true; }));
        l.add(new Cfg("nested proceed async, scheduler deadline + foreign interrupt", Fam.NESTED)
                .with(c -> { c.deadline = true; c.scheduler = true; c.canceller = false; c.interrupter = true; }));
        l.add(new Cfg("nested proceed sync, caller interrupt", Fam.NESTED)
                .with(c -> { c.async = false; c.canceller = false; c.interrupter = true; }));
        l.add(new Cfg("nested proceed sync, caller interrupt + deadline", Fam.NESTED)
                .with(c -> { c.async = false; c.canceller = false; c.interrupter = true; c.deadline = true; }));
        l.add(new Cfg("nested proceed sync, deadline, stage never completes", Fam.NESTED)
                .with(c -> { c.async = false; c.canceller = false; c.deadline = true; c.stageCompletes = false; }));
        l.add(new Cfg("nested proceed sync, parent cancel + deadline", Fam.NESTED)
                .with(c -> { c.async = false; c.parentCancel = true; c.deadline = true; }));
        l.add(new Cfg("nested proceed sync, caller interrupt + parent cancel", Fam.NESTED)
                .with(c -> { c.async = false; c.parentCancel = true; c.interrupter = true; }));
        l.add(new Cfg("nested proceed async, cancel + foreign interrupt", Fam.NESTED)
                .with(c -> { c.interrupter = true; }));
        l.add(new Cfg("interceptor's own wait, sync caller interrupt, remapping hook", Fam.NESTED)
                .with(c -> { c.async = false; c.canceller = false; c.interrupter = true; c.icptWait = true; c.remapHook = true; }));
        return l;
    }

    public static void main(String[] args) {
        Variant v = Variant.valueOf(args.length > 0 ? args[0] : "TEXT");
        EnumSet<Plant> plants = EnumSet.noneOf(Plant.class);
        for (int i = 1; i < args.length; i++) plants.add(Plant.valueOf(args[i]));
        TreeMap<String, Integer> rowFails = new TreeMap<>();
        long total = 0;
        for (Cfg base : scenarios()) {
            Cfg cfg = base.copyAs(v, plants);
            Report r = explore(cfg);
            total += r.states();
            System.out.printf("%-62s %9d states  %s%n", cfg.name, r.states(), r.firstMsg().isEmpty() ? "ok" : String.join(", ", r.firstMsg().keySet()));
            for (var e : r.firstMsg().entrySet()) {
                rowFails.merge(e.getKey(), 1, Integer::sum);
                System.out.println("    " + e.getKey() + ": " + e.getValue());
                System.out.println("      trace: " + String.join(" > ", r.firstTrace().get(e.getKey())));
            }
        }
        System.out.println("variant " + v + " plants " + plants + ": " + total + " states; rows failing: " + (rowFails.isEmpty() ? "none" : rowFails));
    }
}
