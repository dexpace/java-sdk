#!/bin/bash
CP=$(cat cp.txt); export JAVA_TOOL_OPTIONS= _JAVA_OPTIONS=
J=/usr/lib/jvm/java-11-openjdk-amd64/bin/java
for i in 1 2; do echo "plant, 400: $($J -Dplant.OWN_FLAGS_ONLY=true -cp "out:$CP" Rows boundKind 400 2>&1 | grep -v -E 'Picked|WARN' | tail -1)"; done
echo "plant, 200: $($J -Dplant.OWN_FLAGS_ONLY=true -cp "out:$CP" Rows boundKind 200 2>&1 | grep -v -E 'Picked|WARN' | tail -1)"
echo "clean, 400: $($J -cp "out:$CP" Rows boundKind 400 2>&1 | grep -v -E 'Picked|WARN' | tail -1)"
