#!/bin/bash
# The design text's abort rule (-Dtext.abortRule=true): the 15 scenarios clean at 200, then each plant at 400, JDK 8.
CP=$(cat cp.txt); export JAVA_TOOL_OPTIONS= _JAVA_OPTIONS=
J=/usr/lib/jvm/java-8-openjdk-amd64/bin/java
$J -Dtext.abortRule=true -cp "out:$CP" Suite 200 2>&1 | grep -v -E 'Picked|WARN'
for s in boundKind2; do echo "clean $s: $($J -Dtext.abortRule=true -cp "out:$CP" Rows $s 200 2>&1 | grep -v -E 'Picked|WARN' | tail -1)"; done
while read s plant; do
  echo "$plant ($s): $($J -Dtext.abortRule=true -Dplant.$plant=true -cp "out:$CP" Rows $s 400 2>&1 | grep -v -E 'Picked|WARN' | tail -1)"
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
