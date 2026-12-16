package proto;

import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;

/**
 * A prototype of the per-call state of the pipeline plugins system design (SD-25, SD-26, SD-27), built from the
 * primitives the engine will use: the flags word and the region, hook and leaf fields as field-updater
 * compare-and-sets, a region table with a ReentrantLock, Thread.interrupt(), a leaf extending AtomicInteger that is its
 * stage's whenComplete callback. Each plant reverts one fix (system property plant.NAME).
 */
public final class CallState {
    // ---- plants
    static boolean p(String n) { return Boolean.getBoolean("plant." + n); }
    public static final boolean CHECK_THEN_WRITE = p("CHECK_THEN_WRITE");
    public static final boolean EXIT_WITHOUT_LOCK = p("EXIT_WITHOUT_LOCK");
    public static final boolean EVERY_INTERRUPT_DELIVERED = p("EVERY_INTERRUPT_DELIVERED");
    public static final boolean SELF_INTERRUPT = p("SELF_INTERRUPT");
    public static final boolean HOOK_LIST_AND_FLAG = p("HOOK_LIST_AND_FLAG");
    public static final boolean HOOKS_UNDER_LOCK = p("HOOKS_UNDER_LOCK");
    public static final boolean NO_RECHECK = p("NO_RECHECK");
    public static final boolean REREAD_BEFORE_REGISTER = p("REREAD_BEFORE_REGISTER");
    public static final boolean NO_SELF_CHECK = p("NO_SELF_CHECK");
    public static final boolean DROP_ON_FAILURE = p("DROP_ON_FAILURE");
    public static final boolean REGISTER_NO_CANCEL_CHECK = p("REGISTER_NO_CANCEL_CHECK");
    public static final boolean NO_OWNER_CHECK = p("NO_OWNER_CHECK");
    public static final boolean REJECT_ENDS_AT_ONCE = p("REJECT_ENDS_AT_ONCE");
    public static final boolean LATE_ATT_HOOKS = p("LATE_ATT_HOOKS");
    /** Before this review's fix: a thread of the region takes the table's lock with lock(), which hides its flag while it waits. */
    public static final boolean LOCK_IN_REGION = p("LOCK_IN_REGION");
    /** Round 6's scope: only a thread inside this call's regions uses the yielding loop; an entry takes lock(). */
    public static final boolean ENTRY_LOCK = p("ENTRY_LOCK");
    /** Round 6's text: SD-33's check and the nested driver read the call's own flags only, not its parent's. */
    public static final boolean OWN_FLAGS_ONLY = p("OWN_FLAGS_ONLY");
    /** Before round 6's fix: the cascade cancels each bound call as cancelled, whatever aborted the parent. */
    public static final boolean BOUND_AS_CANCELLED = p("BOUND_AS_CANCELLED");
    /** Testing probe: the check reads the call's own flags and its direct parent's only. */
    public static final boolean DIRECT_PARENT_ONLY = p("DIRECT_PARENT_ONLY");
    /** Testing probe: the driver's wake check (SD-26) reads the call's own flags only; the region end keeps the walk. */
    public static final boolean DRIVER_OWN_FLAGS = p("DRIVER_OWN_FLAGS");
    /** Testing probe: the region end reads the call's own flags only; the driver keeps the walk. */
    public static final boolean REGION_OWN_FLAGS = p("REGION_OWN_FLAGS");
    /** A probe's pause under the cancel's lock, before it reads the snapshotted threads' flags (null in Lincheck runs). */
    public static volatile Runnable underLockBeforeReads;
    /** A probe's pause after the cancel released the table's lock, before its cascade (null in Lincheck runs). */
    public static volatile Runnable afterLockBeforeCascade;

    /** A thread inside a region takes the table's lock without parking, so its interrupt flag stays readable. */
    static void lockInRegion(Table t) {
        if (LOCK_IN_REGION) { t.lock.lock(); return; }
        while (!t.lock.tryLock()) Thread.yield();
    }

    /** Every other acquisition (an entry, a registration, an owner's return, the cancel): the same loop, or lock() under ENTRY_LOCK. */
    static void lockAny(Table t) {
        if (ENTRY_LOCK) { t.lock.lock(); return; }
        while (!t.lock.tryLock()) Thread.yield();
    }

    public static final int CANCELLED = 1, DEADLINE = 2, DONE = 4, ABORT = CANCELLED | DEADLINE;

    // ---- the flags word
    volatile int flags;
    static final AtomicIntegerFieldUpdater<CallState> FLAGS = AtomicIntegerFieldUpdater.newUpdater(CallState.class, "flags");

    /** Sets an abort bit only while done is clear; true for the abort that runs the cancel's cascade. */
    boolean abortFlags(int bit) {
        if (CHECK_THEN_WRITE) {
            int f = flags;
            if ((f & DONE) != 0 || (f & ABORT) != 0) return false;
            FLAGS.getAndAdd(this, bit); // getAndUpdate here hides the race from Lincheck (CtwProbe)
            return true;
        }
        for (;;) {
            int f = flags;
            if ((f & DONE) != 0 || (f & ABORT) != 0) return false;
            if (FLAGS.compareAndSet(this, f, f | bit)) return true;
        }
    }

    /** The engine's done flag: set only while no abort bit is. */
    public boolean markDone() {
        if (CHECK_THEN_WRITE) {
            if ((flags & ABORT) != 0) return false;
            FLAGS.getAndAdd(this, DONE);
            return true;
        }
        for (;;) {
            int f = flags;
            if ((f & ABORT) != 0) return false;
            if (FLAGS.compareAndSet(this, f, f | DONE)) return true;
        }
    }

    public boolean isAborted() { return (flags & ABORT) != 0; }

    // ---- the region field and table
    public static final class Table {
        public final ReentrantLock lock = new ReentrantLock();
        final ArrayList<Thread> inside = new ArrayList<>();
        final ArrayList<Thread> delivered = new ArrayList<>();
        final ArrayList<Object> regs = new ArrayList<>();
    }

    volatile Object region; // null, the owner Thread, or a Table
    static final AtomicReferenceFieldUpdater<CallState, Object> REGION =
            AtomicReferenceFieldUpdater.newUpdater(CallState.class, Object.class, "region");

    Table table() {
        for (;;) {
            Object r = region;
            if (r instanceof Table) return (Table) r;
            Table t = new Table();
            if (r != null) t.inside.add((Thread) r);
            if (REGION.compareAndSet(this, r, t)) return t;
        }
    }

    public Table tableOrNull() { Object r = region; return r instanceof Table ? (Table) r : null; }

    public void enter() throws InterruptedIOException {
        Thread me = Thread.currentThread();
        for (;;) {
            Object r = region;
            if (r == null && REGION.compareAndSet(this, null, me)) return;
            if (r instanceof Thread) { table(); continue; }
            if (r instanceof Table) {
                Table t = (Table) r;
                lockAny(t);
                try {
                    if ((flags & ABORT) != 0) throw new InterruptedIOException("cancelled");
                    t.inside.add(me);
                } finally { t.lock.unlock(); }
                return;
            }
        }
    }

    public void exit() {
        Thread me = Thread.currentThread();
        if (REGION.compareAndSet(this, me, null)) return;
        Table t = (Table) region;
        if (!EXIT_WITHOUT_LOCK) lockInRegion(t);
        try {
            t.inside.remove(me);
            if (t.delivered.remove(me)) Thread.interrupted();
        } finally { if (!EXIT_WITHOUT_LOCK) t.lock.unlock(); }
    }

    // ---- forks and bound calls (registrations in the table)
    public static final class Fork {
        final Fork owner; volatile boolean returned; volatile boolean cancelled; final ArrayList<Fork> children = new ArrayList<>();
        public Fork(Fork owner) { this.owner = owner; }
        public boolean isCancelled() { return cancelled; }
    }

    /** Registers a fork owned by {@code owner} (null: the call); false when refused (the fork is cancelled). */
    public boolean register(Fork f) {
        Table t = table();
        lockAny(t);
        try {
            boolean refuse = (!REGISTER_NO_CANCEL_CHECK && (flags & (ABORT | DONE)) != 0)
                    || (!NO_OWNER_CHECK && f.owner != null && f.owner.returned);
            if (refuse) { f.cancelled = true; return false; }
            t.regs.add(f);
            if (f.owner != null) f.owner.children.add(f);
            return true;
        } finally { t.lock.unlock(); }
    }

    /** The call this one is bound to (SD-21), or null. */
    public volatile CallState parent;

    /** Registers a call bound to this one (SD-27); false when refused (then it is cancelled with this call's abort). */
    public boolean registerBound(CallState child) {
        child.parent = this;
        Table t = table();
        lockAny(t);
        boolean refuse;
        try {
            refuse = (flags & (ABORT | DONE)) != 0;
            if (!refuse) t.regs.add(child);
        } finally { t.lock.unlock(); }
        if (refuse) child.cancel((flags & ABORT) != 0 ? flags & ABORT : CANCELLED);
        return !refuse;
    }

    /** Whether this call, or a call it is bound to, is aborted: an interrupt then is that abort's. */
    public boolean abortedHereOrAbove() {
        if (isAborted()) return true;
        if (OWN_FLAGS_ONLY) return false;
        CallState p = parent;
        if (DIRECT_PARENT_ONLY) return p != null && p.isAborted();
        return p != null && p.abortedHereOrAbove();
    }

    /** SD-26: a driver woken by an interrupt cancels its call only when neither it nor a call it is bound to is aborted. */
    public void driverWakeCheck() {
        if (Thread.currentThread().isInterrupted() && !(DRIVER_OWN_FLAGS ? isAborted() : abortedHereOrAbove())) cancel(CANCELLED);
    }

    /** SD-33's check at a region's end: an interrupt on a thread of a call not yet aborted cancels it as that interrupt. */
    public void regionEndCheck() {
        if (Thread.currentThread().isInterrupted() && !(REGION_OWN_FLAGS ? isAborted() : abortedHereOrAbove())) cancel(CANCELLED);
    }

    public int abortBits() { return flags & ABORT; }

    /** An owner's return: marks it returned under the lock, then cancels its forks. */
    public void ownerReturns(Fork owner) {
        Table t = table();
        ArrayList<Fork> kids;
        lockAny(t);
        try { owner.returned = true; kids = new ArrayList<>(owner.children); } finally { t.lock.unlock(); }
        for (Fork k : kids) k.cancelled = true;
    }

    // ---- hooks: one field, empty, one hook, an array, or a marker
    static final class Marker { final String name; Marker(String n) { name = n; } }
    static final Marker CALL_MARKER = new Marker("call");
    volatile Object hooks;
    static final AtomicReferenceFieldUpdater<CallState, Object> HOOKS =
            AtomicReferenceFieldUpdater.newUpdater(CallState.class, Object.class, "hooks");
    // the plant's list beside a flag
    volatile ArrayList<Runnable> hookList; volatile boolean hooksAborted;

    public void registerHook(Runnable h) {
        if (HOOK_LIST_AND_FLAG) {
            if (hooksAborted) { h.run(); return; }
            ArrayList<Runnable> l = hookList;
            if (l == null) { l = new ArrayList<>(); hookList = l; }
            l.add(h);
            return;
        }
        for (;;) {
            Object cur = hooks;
            if (cur instanceof Marker) { h.run(); return; }
            Object next;
            if (cur == null) next = h;
            else if (cur instanceof Runnable) next = new Runnable[] {(Runnable) cur, h};
            else { Runnable[] a = (Runnable[]) cur; Runnable[] b = java.util.Arrays.copyOf(a, a.length + 1); b[a.length] = h; next = b; }
            if (HOOKS.compareAndSet(this, cur, next)) return;
        }
    }

    void fireHooks(Marker marker) {
        if (HOOK_LIST_AND_FLAG) {
            hooksAborted = true;
            ArrayList<Runnable> l = hookList;
            if (l != null) { hookList = null; for (Runnable h : l) h.run(); }
            return;
        }
        for (;;) {
            Object cur = hooks;
            if (cur == CALL_MARKER) return;
            if (cur instanceof Marker && marker != CALL_MARKER) return;
            if (HOOKS.compareAndSet(this, cur, marker)) {
                if (cur instanceof Runnable) ((Runnable) cur).run();
                else if (cur instanceof Runnable[]) for (Runnable h : (Runnable[]) cur) h.run();
                return;
            }
        }
    }

    /** The next attempt's start: swap the field back to empty, never the call's marker. */
    public void startAttempt() {
        for (;;) {
            Object cur = hooks;
            if (cur == CALL_MARKER) return;
            if (HOOKS.compareAndSet(this, cur, null)) return;
        }
    }

    /** The plant: an attempt that failed drops its hooks. */
    public void attemptFailed() { if (DROP_ON_FAILURE) startAttempt(); }

    // ---- the leaf field
    volatile Leaf leaf;

    // ---- cancel (SD-27's order)
    public void cancel(int bit) {
        if (!abortFlags(bit)) return;
        Table t = table();
        ArrayList<Thread> threads; ArrayList<Object> regs;
        lockAny(t);
        try {
            threads = new ArrayList<>(t.inside);
            regs = new ArrayList<>(t.regs);
            Runnable pause = underLockBeforeReads; if (pause != null) pause.run();
            for (Thread u : threads) {
                if (u == Thread.currentThread() && !SELF_INTERRUPT) continue;
                if (EVERY_INTERRUPT_DELIVERED) { u.interrupt(); t.delivered.add(u); }
                else if (!u.isInterrupted()) { u.interrupt(); t.delivered.add(u); }
            }
            if (HOOKS_UNDER_LOCK) fireHooks(CALL_MARKER);
        } finally { t.lock.unlock(); }
        Runnable pause2 = afterLockBeforeCascade; if (pause2 != null) pause2.run();
        int abort = flags & ABORT; // this call's abort: the bit this cancel set
        for (Object o : regs) {
            if (o instanceof Fork) ((Fork) o).cancelled = true;
            else ((CallState) o).cancel(BOUND_AS_CANCELLED ? CANCELLED : abort); // each bound call with this call's abort
        }
        if (!HOOKS_UNDER_LOCK) fireHooks(CALL_MARKER);
        Leaf l = leaf;
        if (l != null) l.tryEnd(bit == DEADLINE ? Leaf.L_DEADLINE : Leaf.L_CANCELLED);
    }

    // ---- responses
    public static final class Resp {
        public final AtomicInteger closes = new AtomicInteger(); public volatile boolean delivered;
        public void close() { closes.incrementAndGet(); }
    }

    // ---- a fake scheduler whose tasks a test fires or inspects
    public static final class Task {
        final Runnable r; volatile boolean cancelled, fired; final Object holds;
        Task(Runnable r, Object holds) { this.r = r; this.holds = holds; }
        public void cancel() { cancelled = true; }
        public void fire() { if (!cancelled && !fired) { fired = true; r.run(); } }
        public boolean live() { return !cancelled && !fired; }
    }
    public static final class Scheduler {
        public volatile Task last; public final boolean rejects;
        public Scheduler(boolean rejects) { this.rejects = rejects; }
        Task schedule(Runnable r, Object holds) {
            if (rejects) throw new java.util.concurrent.RejectedExecutionException("shut down");
            Task t = new Task(r, holds); last = t; return t;
        }
    }

    /** The continuation's driver: hands the leaf to the executor; counts resumptions. */
    public final Executor executor;
    public final AtomicInteger resumptions = new AtomicInteger();
    public final CompletableFuture<Resp> future = new CompletableFuture<>();
    public CallState(Executor executor) { this.executor = executor; }

    /** The engine after its leaf resumes. */
    void resume(Leaf l) {
        resumptions.incrementAndGet();
        int s = l.get();
        if (s == Leaf.L_COMPLETED) {
            Resp r = l.value;
            if (r == null) { future.completeExceptionally(new java.io.IOException("stage failed")); return; }
            if (markDone()) { r.delivered = true; if (!future.complete(r)) r.close(); }
            else { r.close(); attemptFailed(); future.completeExceptionally(new InterruptedIOException("aborted")); }
        } else {
            attemptFailed();
            future.completeExceptionally(s == Leaf.L_DEADLINE ? new java.util.concurrent.TimeoutException("deadline") : new InterruptedIOException("cancelled"));
        }
    }

    // ---- the leaf (SD-25)
    public static final class Leaf extends AtomicInteger implements BiConsumer<Resp, Throwable> {
        static final int L_PENDING = 0, L_COMPLETED = 1, L_CANCELLED = 2, L_DEADLINE = 3;
        final CallState call; volatile Task timer; Resp value;
        Leaf(CallState call) { this.call = call; }

        @Override public void accept(Resp r, Throwable e) {
            if (compareAndSet(L_PENDING, L_COMPLETED)) { value = r; clearTimer(); handOff(); }
            else if (r != null) r.close(); // the loser closes a late Response
        }

        boolean tryEnd(int state) {
            if (!compareAndSet(L_PENDING, state)) return false;
            clearTimer(); handOff(); return true;
        }

        void clearTimer() { Task t = timer; if (t != null) { timer = null; t.cancel(); } }
        void handOff() { call.executor.execute(() -> call.resume(this)); }
    }

    /**
     * awaitStage: fast check, record, arm the timer, self-check, register the callback, re-read the flags. Returns
     * true when the call ended or will resume through the driver.
     */
    public void awaitStage(CompletableFuture<Resp> stage, Scheduler scheduler) {
        // (2) fast check
        if (stage.isDone()) { Leaf l = new Leaf(this); l.lazySet(Leaf.L_COMPLETED); l.value = stage.getNow(null); resume(l); return; }
        Leaf l = new Leaf(this);
        leaf = l; // (6) record
        if (scheduler != null) {
            try {
                l.timer = scheduler.schedule(() -> cancel(DEADLINE), l);
                if (!NO_SELF_CHECK && l.get() != Leaf.L_PENDING) l.clearTimer();
            } catch (java.util.concurrent.RejectedExecutionException rej) {
                cancel(CANCELLED); // SD-26: the leaf cancels the call, then goes on as (6)
                if (REJECT_ENDS_AT_ONCE) { resumptions.incrementAndGet(); future.completeExceptionally(rej); }
            }
        }
        if (REREAD_BEFORE_REGISTER) {
            int f = flags;
            if ((f & ABORT) != 0) { l.tryEnd((f & CANCELLED) != 0 ? Leaf.L_CANCELLED : Leaf.L_DEADLINE); return; }
            stage.whenComplete(l);
            return;
        }
        stage.whenComplete(l); // register
        if (NO_RECHECK) return;
        int f = flags; // re-read
        if ((f & ABORT) != 0) l.tryEnd((f & CANCELLED) != 0 ? Leaf.L_CANCELLED : Leaf.L_DEADLINE);
    }
}
