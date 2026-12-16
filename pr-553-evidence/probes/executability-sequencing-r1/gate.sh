msg=/dev/null   # unused by a merge, which keeps its title (§2.2)
d=$(mktemp -d)
x='-x :sdk-shrink-test:r8Run'   # only where §1.5's Google row fails; empty (x=) where it passes
keep() {  # prints each class a keep rule names that no module compiled
  for c in $(sed -nE 's/^-keep[a-z]* (class|interface|enum) (org\.dexpace\.[A-Za-z0-9_.$]+) .*/\2/p' \
               sdk-*/src/main/resources/META-INF/proguard/*.pro); do
    ls sdk-*/build/classes/kotlin/main/"$(printf %s "$c" | tr . /)".class > /dev/null 2>&1 || echo "$c"
  done
}
changed=$({ git diff --name-only HEAD; git ls-files --others --exclude-standard; } | sort -u)
if printf '%s\n' "$changed" |
    grep -qE '\.gradle\.kts$|^gradle|^build-logic/|^config/|^\.editorconfig$|/META-INF/(proguard|services)/'; then
  set -- build            # every module, the gate, :koverVerify and, unless $x skips it, r8Run
elif printf '%s\n' "$changed" | grep -q '^sdk-'; then
  set -- $(printf '%s\n' "$changed" | awk -F/ '/^sdk-/ {print ":" $1 ":check"}' | sort -u) \
    :koverVerify :sdk-example:check :sdk-shrink-test:check
  printf '%s\n' "$changed" | grep -qE '^sdk-(core/src/main|benchmarks)/' &&
    set -- "$@" :sdk-benchmarks:verifyAllocations
else
  set -- help             # no module touched: documents only
fi
python3.14 .claude/skills/java-sdk-curating-skills/scripts/skills_lint.py > "$d/check.log" 2>&1 &&
  ./gradlew "$@" $x >> "$d/check.log" 2>&1 && { [ "$1" = help ] || [ -z "$(keep)" ]; } &&
  git add -A && if git rev-parse -q --verify MERGE_HEAD > /dev/null; then git commit --no-edit
  else git commit -F "$msg"; fi
