package probe

import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater
import java.util.concurrent.locks.ReentrantLock

// Models of the per-call state the system design's SD-25/SD-27 and §6.2.3 describe, each raced by two threads
// released by a barrier. Each model has the reading the text admits and the one it must mean.

private fun spin(max: Int) {
    val n = ThreadLocalRandom.current().nextInt(max)
    var x = 0L
    for (i in 0 until n) x += i
    if (x == -1L) println()
}

private fun race(rounds: Int, a: () -> Unit, b: () -> Unit, after: () -> Unit) {
    val barrier = CyclicBarrier(2)
    for (i in 0 until rounds) {
        val t = Thread { barrier.await(); b() }
        t.start()
        barrier.await()
        a()
        t.join()
        after()
    }
}

// ---------------------------------------------------------------------------------------------------------------
// A. Region handshake (SD-27): one owner thread kept lock-free in a field; the first cancel publishes a lock by CAS.
//    Reading 1: the lock is published unheld, then taken. Reading 2: published already held by the cancel.
//    Bad outcome: the cancel's interrupt reaches the thread after it left its region (stale interrupt, ASYNC-4).
// ---------------------------------------------------------------------------------------------------------------
internal class Table(val lock: ReentrantLock, owner: Thread?) {
    val threads = ArrayList<Thread>().also { if (owner != null) it.add(owner) }
    val delivered = HashSet<Thread>()
    var cancelled = false
}

internal class Regions(private val publishHeld: Boolean, private val recordOnlyIfClear: Boolean = true) {
    @Volatile @JvmField var state: Any? = null

    fun enter(): Boolean {
        val me = Thread.currentThread()
        while (true) {
            val s = state
            if (s == null) {
                if (U.compareAndSet(this, null, me)) return true
            } else if (s is Table) {
                s.lock.lock()
                try {
                    if (s.cancelled) return false
                    s.threads.add(me)
                    return true
                } finally { s.lock.unlock() }
            } else {
                // second thread: publish an unheld table (no cancel involved)
                val t = Table(ReentrantLock(), s as Thread)
                if (U.compareAndSet(this, s, t)) continue
            }
        }
    }

    fun exit() {
        val me = Thread.currentThread()
        if (U.compareAndSet(this, me, null)) return
        val t = state as Table
        t.lock.lock()
        try {
            t.threads.remove(me)
            if (t.delivered.remove(me)) Thread.interrupted() // clear only what this call's cancel delivered
        } finally { t.lock.unlock() }
    }

    fun cancel() {
        val me = Thread.currentThread()
        while (true) {
            val s = state
            val t: Table
            if (s is Table) {
                t = s
                t.lock.lock()
            } else {
                t = Table(ReentrantLock(), s as Thread?)
                if (publishHeld) t.lock.lock()
                if (!U.compareAndSet(this, s, t)) {
                    if (publishHeld) t.lock.unlock()
                    continue
                }
                Thread.yield() // the cancelling thread may be descheduled here, in either reading
                if (!publishHeld) t.lock.lock()
            }
            try {
                t.cancelled = true
                for (th in t.threads) if (th !== me) {
                    val wasSet = th.isInterrupted
                    th.interrupt()
                    if (!recordOnlyIfClear || !wasSet) t.delivered.add(th)
                }
            } finally { t.lock.unlock() }
            return
        }
    }

    companion object {
        val U: AtomicReferenceFieldUpdater<Regions, Any> =
            AtomicReferenceFieldUpdater.newUpdater(Regions::class.java, Any::class.java, "state")
    }
}

internal fun probeRegions(publishHeld: Boolean, rounds: Int): Int {
    var stale = 0
    var r = Regions(publishHeld)
    var cancelDone = CountDownLatch(1)
    var workerStale = false
    race(rounds, a = {
        // worker: enter, a little work, leave, then wait for the cancel to finish and read the flag
        if (r.enter()) {
            spin(200)
            r.exit()
        }
        while (cancelDone.count > 0L) Thread.yield()
        workerStale = Thread.interrupted()
    }, b = {
        spin(400)
        r.cancel()
        cancelDone.countDown()
    }, after = {
        if (workerStale) stale++
        r = Regions(publishHeld); cancelDone = CountDownLatch(1); workerStale = false
    })
    return stale
}

// ---------------------------------------------------------------------------------------------------------------
// B. A wait meeting a cancel (SD-25 (6), SD-27): the wait records itself in the Call; the cancel sets the flags and
//    resumes what it finds. Reading 1: register, then suspend (no flag check after registering). Reading 2: register,
//    re-read the flags, end at once when set. Bad outcome: the wait is never woken although the call is cancelled.
// ---------------------------------------------------------------------------------------------------------------
internal class Leaf { val state = AtomicInteger(); val woken = CountDownLatch(1)
    fun tryResume(): Boolean = state.compareAndSet(0, 1).also { if (it) woken.countDown() } }

internal class CallB { @Volatile @JvmField var flags = 0; @Volatile @JvmField var leaf: Leaf? = null }

internal fun probeLeaf(recheck: Boolean, rounds: Int): Int {
    var lost = 0
    var c = CallB()
    var l = Leaf()
    race(rounds, a = {
        spin(300)
        c.leaf = l
        if (recheck && c.flags != 0) l.tryResume()   // "registers, then re-reads the flags"
        // the stage never completes in this model: only the cancel can wake the wait
    }, b = {
        spin(300)
        c.flags = 1
        c.leaf?.tryResume()
    }, after = {
        if (l.state.get() == 0) lost++ // both sides are done: nothing can wake it any more
        c = CallB(); l = Leaf()
    })
    return lost
}

// ---------------------------------------------------------------------------------------------------------------
// C. onAbort registration vs firing with no per-call lock (§6.2.3 "allocates a list when the first onAbort hook
//    arrives"). Reading 1: a list, an aborted flag, check-then-add / set-then-snapshot. Reading 2: one field swapped by
//    CAS to a terminal marker; a registration finding the marker runs its hook. Bad outcome: a hook run 0 or 2 times.
// ---------------------------------------------------------------------------------------------------------------
internal class HooksList { @Volatile @JvmField var aborted = false; @JvmField var list: ArrayList<Runnable>? = null
    fun register(h: Runnable) { if (aborted) { h.run(); return }; val l = list ?: ArrayList<Runnable>(2).also { list = it }; l.add(h) }
    fun fire() { aborted = true; val l = list; list = null; l?.forEach { it.run() } } }

internal class HooksCas { @Volatile @JvmField var head: Any? = null
    fun register(h: Runnable) {
        while (true) {
            val cur = head
            if (cur === FIRED) { h.run(); return }
            val next: Any = when (cur) { null -> h; is Runnable -> arrayOf<Any>(cur, h); else -> (cur as Array<Any>).plus(h) }
            if (U.compareAndSet(this, cur, next)) return
        }
    }
    fun fire() {
        val cur = U.getAndSet(this, FIRED)
        when (cur) { null, FIRED -> {}; is Runnable -> cur.run(); else -> (cur as Array<*>).forEach { (it as Runnable).run() } }
    }
    companion object { val FIRED = Any()
        val U: AtomicReferenceFieldUpdater<HooksCas, Any> = AtomicReferenceFieldUpdater.newUpdater(HooksCas::class.java, Any::class.java, "head") }
}

internal fun probeHooks(cas: Boolean, rounds: Int): Pair<Int, Int> {
    var zero = 0; var twice = 0
    var hl = HooksList(); var hc = HooksCas(); var runs = AtomicInteger()
    race(rounds, a = {
        spin(100)
        val h = Runnable { runs.incrementAndGet() }
        if (cas) hc.register(h) else hl.register(h)
    }, b = {
        spin(100)
        if (cas) hc.fire() else hl.fire()
    }, after = {
        when (runs.get()) { 0 -> zero++; 1 -> {}; else -> twice++ }
        hl = HooksList(); hc = HooksCas(); runs = AtomicInteger()
    })
    return zero to twice
}

// ---------------------------------------------------------------------------------------------------------------
// D. Delivery vs cancel (SD-27 "once the engine has delivered ... Call.cancel does nothing"). Reading 1: each side
//    checks the other's volatile flag, then acts. Reading 2: one CAS on one flags word decides. Bad outcome: the abort
//    hook fires on a response the engine delivered (the caller's body read fails), or neither acts.
// ---------------------------------------------------------------------------------------------------------------
internal class CallD { @Volatile @JvmField var delivered = false; @Volatile @JvmField var cancelled = false
    @Volatile @JvmField var flags = 0
    companion object { val F: AtomicIntegerFieldUpdater<CallD> = AtomicIntegerFieldUpdater.newUpdater(CallD::class.java, "flags") } }

internal fun probeDelivery(cas: Boolean, rounds: Int): Int {
    var both = 0
    var c = CallD(); var deliveredAndAborted = AtomicInteger()
    race(rounds, a = {
        spin(100)
        if (cas) {
            if (CallD.F.compareAndSet(c, 0, 2)) deliveredAndAborted.addAndGet(1) // DONE
        } else if (!c.cancelled) { c.delivered = true; deliveredAndAborted.addAndGet(1) }
    }, b = {
        spin(100)
        if (cas) {
            if (CallD.F.compareAndSet(c, 0, 1)) deliveredAndAborted.addAndGet(10) // CANCELLED, fire onAbort
        } else if (!c.delivered) { c.cancelled = true; deliveredAndAborted.addAndGet(10) }
    }, after = {
        if (deliveredAndAborted.get() == 11) both++
        c = CallD(); deliveredAndAborted = AtomicInteger()
    })
    return both
}

// A2: the worker's flag was set before the cancel (a caller interrupted earlier, #259). Reading 1: "delivered" means
// the cancel called interrupt(). Reading 2: it found the flag clear and set it. Bad outcome: the flag is gone after
// the region although this call's cancel did not set it.
internal fun probePriorFlag(recordOnlyIfClear: Boolean, rounds: Int): Int {
    var lostPrior = 0
    var r = Regions(true, recordOnlyIfClear)
    var inRegion = CountDownLatch(1)
    var cancelDone = CountDownLatch(1)
    var kept = true
    race(rounds, a = {
        Thread.currentThread().interrupt() // set before the region, by someone else
        if (r.enter()) {
            inRegion.countDown()
            while (cancelDone.count > 0L) Thread.yield()
            r.exit()
        }
        kept = Thread.interrupted()
    }, b = {
        inRegion.await()
        r.cancel()
        cancelDone.countDown()
    }, after = {
        if (!kept) lostPrior++
        r = Regions(true, recordOnlyIfClear); inRegion = CountDownLatch(1); cancelDone = CountDownLatch(1); kept = true
    })
    return lostPrior
}

public fun main(args: Array<String>) {
    val rounds = if (args.isNotEmpty()) args[0].toInt() else 100_000
    println("java.version=" + System.getProperty("java.version") + " rounds=" + rounds)
    println("A regions, lock published unheld: stale interrupts after leaving = " + probeRegions(false, rounds))
    println("A regions, lock published held:   stale interrupts after leaving = " + probeRegions(true, rounds))
    println("A2 prior flag, delivered = interrupt() called: prior flag lost = " + probePriorFlag(false, rounds / 100))
    println("A2 prior flag, delivered = found clear and set: prior flag lost = " + probePriorFlag(true, rounds / 100))
    println("B wait, register then suspend:          lost wake-ups = " + probeLeaf(false, rounds))
    println("B wait, register then re-read flags:    lost wake-ups = " + probeLeaf(true, rounds))
    val (z1, t1) = probeHooks(false, rounds)
    println("C onAbort, list + flag:   hook run 0 times = $z1, twice = $t1")
    val (z2, t2) = probeHooks(true, rounds)
    println("C onAbort, CAS + marker:  hook run 0 times = $z2, twice = $t2")
    println("D delivery vs cancel, check-then-act: both acted = " + probeDelivery(false, rounds))
    println("D delivery vs cancel, one CAS word:   both acted = " + probeDelivery(true, rounds))
}
