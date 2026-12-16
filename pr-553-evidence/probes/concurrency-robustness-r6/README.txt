Round-6 concurrency-robustness probes (JDK 8u514 unless named; Lincheck 4.0 jars from ../concurrency-r4/lincheck-probe/libs).

lin/   Lincheck over a Java prototype of the per-call state built from the engine's primitives (lin/src/proto/CallState.java):
       flags word, region field + table (ReentrantLock), hook field, leaf extending AtomicInteger as whenComplete callback,
       a fake scheduler. Plants: -Dplant.NAME=true.
  javac -cp "$(cat lin/cp.txt)" -d lin/out lin/src/*.java lin/src/proto/*.java   (JDK 8 javac)
  java -cp "lin/out:$(cat lin/cp.txt)" Rows <scenario> <invocations>            one scenario; prints invocations run
  java -cp ... Suite <invocations> [s1,s2,...]                                    scenarios in one JVM, timed
  lin/rate.sh                                                                     each plant x10 JVMs at BUDGET (200)
  java -cp ... CtwProbe getAndUpdate|updateAndGet|accumulateAndGet|atomicGetAndUpdate|casLoop|getAndAdd|plain 5000
  java -cp lin/out AqsFlag                                                        lock() hides a waiter's flag (any JDK)
  java -Dplant.LOCK_IN_REGION=true|false -cp lin/out ExitFlagProbe                ordered real-thread exit vs cancel
  Exhaust / Overhead: Lincheck exhausts small trees (33/108/381/769 invocations); ~2.4-3.0 s fixed cost per call.
  Logs: plants-8-5000.log (first pass, before two prototype fixes), rate-8-200.log (10/10 each), suite-8-200*.log.

model/ The round-5 models (CallModel.java, NestedCallModel.java) with one plant added to CallModel: AQS_LOCK (the region
       exit takes the table's lock with lock(), whose acquire clears a waiting thread's flag until it holds the lock).
  java -Xss8m -Xmx5g -cp model/out21 CallModel FIXED [AQS_LOCK]   (JDK 21; javac -d model/out21 model/*.java)
  FIXED: 729,213 states, none failing (5.4 s); NestedCallModel FIXED 79,135 states (0.65 s).
  FIXED AQS_LOCK: 738,014 states; PRIOR_FLAG_SURVIVES 3, CALLER_FLAG 2 (model/aqs.log).
