#!/bin/bash
# Each plant once per JDK at BUDGET invocations (Lincheck seeds Random(0), so one JVM per plant and JDK suffices);
# prints the invocation each plant failed at, per JDK.
CP=$(cat cp.txt); export JAVA_TOOL_OPTIONS= _JAVA_OPTIONS=
BUDGET=${BUDGET:-400}
for jdk in 8 11 17 21; do
  J=/usr/lib/jvm/java-$jdk-openjdk-amd64/bin/java
  echo "== $($J -version 2>&1 | head -1)"
  while read s plant; do
    out=$($J -Dplant.$plant=true -cp "out:$CP" Rows $s $BUDGET 2>&1 | grep -v -E 'Picked|WARN' | tail -1)
    echo "$plant ($s) budget=$BUDGET: $out"
  done <<LIST
leafNoStage NO_RECHECK
leafLate REREAD_BEFORE_REGISTER
timer NO_SELF_CHECK
flags CHECK_THEN_WRITE
hookRegister HOOK_LIST_AND_FLAG
dropOnFailure DROP_ON_FAILURE
regionExit EXIT_WITHOUT_LOCK
priorFlag EVERY_INTERRUPT_DELIVERED
priorFlag LOCK_IN_REGION
forkCancel REGISTER_NO_CANCEL_CHECK
forkOwner NO_OWNER_CHECK
crossCall ENTRY_LOCK
boundKind OWN_FLAGS_ONLY
boundKind BOUND_AS_CANCELLED
LIST
done
