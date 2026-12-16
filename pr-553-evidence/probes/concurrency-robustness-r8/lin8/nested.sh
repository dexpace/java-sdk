#!/bin/bash
CP=$(cat cp.txt); export JAVA_TOOL_OPTIONS= _JAVA_OPTIONS=
for jdk in 8 17; do J=/usr/lib/jvm/java-$jdk-openjdk-amd64/bin/java
  for f in false true; do echo "jdk $jdk: $($J -Dfix=$f -cp "out2:out:$CP" proto.NestedHandle race 400 2>&1 | grep -v -E 'Picked|WARN' | tail -1)"; done
done
