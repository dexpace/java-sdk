keep() {  # prints each class a keep rule names that no module compiled
  for c in $(sed -nE 's/^-keep[a-z]* (class|interface|enum) (org\.dexpace\.[A-Za-z0-9_.$]+) .*/\2/p' \
               sdk-*/src/main/resources/META-INF/proguard/*.pro); do
    ls sdk-*/build/classes/kotlin/main/"$(printf %s "$c" | tr . /)".class > /dev/null 2>&1 || echo "$c"
  done
}
[ -z "$(keep)" ] && echo "keep: clean" || { echo "keep: stale"; keep; }
