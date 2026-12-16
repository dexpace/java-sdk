#!/bin/bash
D=/tmp/claude-0/s/270675820248/scratchpad/sd
C=/root/.gradle/caches/modules-2/files-2.1
CP=$(cat $D/cp.txt)
STD=$(ls $C/org.jetbrains.kotlin/kotlin-stdlib/2.4.0/*/kotlin-stdlib-2.4.0.jar)
OUT=$1; shift
java -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -cp "$STD${EXTRA_CP:+:$EXTRA_CP}" -jvm-target 1.8 -jdk-home /usr/lib/jvm/java-8-openjdk-amd64 -Xexplicit-api=strict -Werror -jvm-default=no-compatibility -d "$OUT" "$@" > $D/kc.log 2>&1
rc=$?
grep -v '^Picked up' $D/kc.log
echo "kotlinc exit=$rc"
