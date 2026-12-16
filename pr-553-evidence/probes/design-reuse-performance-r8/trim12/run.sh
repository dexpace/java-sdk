#!/bin/bash
# Twelve §10.9 scenarios over the concurrency angle's round-7 prototype (read-only), JDK 8u, one JVM per run:
# every scenario at 200 invocations, against each at twice the invocation where its latest plant fails (rate7-8-200.log).
R=$(dirname "$0"); L=/tmp/claude-0/s/270675820248/scratchpad/probes/concurrency-robustness-r7/lin7
CP=$(cat $R/cp.txt); export JAVA_TOOL_OPTIONS= _JAVA_OPTIONS=
J=/usr/lib/jvm/java-8-openjdk-amd64/bin/java
FULL="leafNoStage:200,leafLate:200,timer:200,flags:200,hookRegister:200,dropOnFailure:200,regionExit:200,priorFlag:200,forkCancel:200,forkOwner:200,crossCall:200,boundKind:200"
TRIM="leafNoStage:8,leafLate:24,timer:62,flags:20,hookRegister:24,dropOnFailure:22,regionExit:80,priorFlag:154,forkCancel:8,forkOwner:4,crossCall:34,boundKind:200"
$J -version 2>&1 | head -1
for i in 1 2 3; do
  echo "run $i full"; $J -cp "$R/out:$L/out:$CP" PerBudget "$FULL" 2>&1 | grep -v -E 'Picked|WARN'
  echo "run $i trimmed"; $J -cp "$R/out:$L/out:$CP" PerBudget "$TRIM" 2>&1 | grep -v -E 'Picked|WARN'
  uptime
done
