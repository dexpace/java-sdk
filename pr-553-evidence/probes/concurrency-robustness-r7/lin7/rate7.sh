#!/bin/bash
# Each plant N JVMs at BUDGET invocations; prints kills and the invocation each failed at.
CP=$(cat cp.txt); export JAVA_TOOL_OPTIONS= _JAVA_OPTIONS=
J=${J:-/usr/lib/jvm/java-8-openjdk-amd64/bin/java}; BUDGET=${BUDGET:-200}; N=${N:-3}
while read s plant; do
  kills=0; at=""
  for i in $(seq $N); do
    out=$($J -Dplant.$plant=true -cp "out:$CP" Rows $s $BUDGET 2>&1 | grep -v -E 'Picked|WARN' | tail -1)
    if echo "$out" | grep -q FAILED; then kills=$((kills+1)); at="$at $(echo "$out" | sed -E 's/.* ran=([0-9]+) .*/\1/')"; fi
  done
  echo "$plant ($s) budget=$BUDGET killed $kills/$N at:$at"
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
