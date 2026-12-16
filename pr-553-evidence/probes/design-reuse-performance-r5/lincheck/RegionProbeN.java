import org.jetbrains.lincheck.Lincheck;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.concurrent.locks.ReentrantLock;

// SD-27's region handshake built from the real primitives: an owner field entered and left by CAS, a region table
// published by CAS holding a ReentrantLock, the threads inside and the threads delivered to (found clear and set).
public class RegionProbeN {
    static final class Table { final ReentrantLock lock = new ReentrantLock(); final ArrayList<Thread> inside = new ArrayList<>(); final HashSet<Thread> delivered = new HashSet<>(); }
    static final class Call {
        volatile Object region; volatile int flags;
        static final AtomicReferenceFieldUpdater<Call, Object> R = AtomicReferenceFieldUpdater.newUpdater(Call.class, Object.class, "region");
        final boolean plantExitWithoutLock;
        Call(boolean plant) { plantExitWithoutLock = plant; }
        void enter() { R.compareAndSet(this, null, Thread.currentThread()); }
        void exit() {
            Thread me = Thread.currentThread();
            if (R.compareAndSet(this, me, null)) return;
            Table t = (Table) region;
            if (!plantExitWithoutLock) t.lock.lock();
            try { t.inside.remove(me); if (t.delivered.remove(me)) Thread.interrupted(); }
            finally { if (!plantExitWithoutLock) t.lock.unlock(); }
        }
        void cancel() {
            flags = 1;
            Table t = new Table();
            while (true) {
                Object r = region;
                if (r instanceof Table) { t = (Table) r; break; }
                t.inside.clear(); if (r != null) t.inside.add((Thread) r);
                if (R.compareAndSet(this, r, t)) break;
            }
            t.lock.lock();
            try {
                for (Thread u : new ArrayList<>(t.inside)) {
                    if (u == Thread.currentThread()) continue;
                    if (!u.isInterrupted()) { u.interrupt(); t.delivered.add(u); }
                }
            } finally { t.lock.unlock(); }
        }
    }
    public static void main(String[] args) {
        boolean plant = args.length > 0 && args[0].equals("plant");
        try {
            Lincheck.runConcurrentTest(Integer.getInteger("inv", 5000), () -> {
                Call call = new Call(plant);
                boolean[] stale = new boolean[1];
                Thread worker = new Thread(() -> {
                    call.enter();
                    call.exit();
                    stale[0] = Thread.currentThread().isInterrupted(); // the pooled thread's next task
                });
                Thread canceller = new Thread(call::cancel);
                worker.start(); canceller.start();
                try { worker.join(); canceller.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                if (stale[0]) throw new AssertionError("the worker's next task sees the cancel's interrupt");
            });
            System.out.println((plant ? "plant" : "protocol") + ": no failure found");
        } catch (Throwable t) {
            String m = String.valueOf(t.getMessage());
            System.out.println((plant ? "plant" : "protocol") + ": " + t.getClass().getSimpleName() + ": " + m.substring(0, Math.min(300, m.length())).replace('\n', ' '));
        }
    }
}
