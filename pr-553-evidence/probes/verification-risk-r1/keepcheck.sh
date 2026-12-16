for c in $(sed -nE 's/^-keep[a-z]* (class|interface|enum) (org\.dexpace\.[A-Za-z0-9_.$]+) .*/\2/p' sdk-*/src/main/resources/META-INF/proguard/*.pro); do
  ls sdk-*/build/classes/kotlin/main/"$(printf %s "$c" | tr . /)".class >/dev/null 2>&1 || echo "no class: $c"
done
