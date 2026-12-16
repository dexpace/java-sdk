#!/bin/bash
# For each scenario's plants: Lincheck at a budget; prints invocations run until the failure, and the time.
CP=$(cat cp.txt); export JAVA_TOOL_OPTIONS= _JAVA_OPTIONS=
J=${J:-/usr/lib/jvm/java-8-openjdk-amd64/bin/java}
BUDGET=${BUDGET:-5000}
while read s plant; do
  timeout 900 $J -Dplant.$plant=true -cp "out:$CP" Rows $s $BUDGET 2>&1 | grep -v -E 'Picked|WARN' | tail -1 | sed "s/^/$plant /"
done <<LIST
flags CHECK_THEN_WRITE
regionExit EXIT_WITHOUT_LOCK
priorFlag EVERY_INTERRUPT_DELIVERED
selfInterrupt SELF_INTERRUPT
hookRegister HOOK_LIST_AND_FLAG
hooksUnderLock HOOKS_UNDER_LOCK
leafNoStage NO_RECHECK
leafLate REREAD_BEFORE_REGISTER
leafLate NO_RECHECK
timer NO_SELF_CHECK
dropOnFailure DROP_ON_FAILURE
forkCancel REGISTER_NO_CANCEL_CHECK
forkOwner NO_OWNER_CHECK
rejectSchedule REJECT_ENDS_AT_ONCE
LIST
