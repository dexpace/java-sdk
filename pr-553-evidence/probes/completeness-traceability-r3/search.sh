#!/bin/bash
out=$1; shift
: > "$out"
for t in "$@"; do
  gh api -X GET search/issues -f q="repo:dexpace/java-sdk is:issue $t" -f per_page=100 --paginate \
    --jq '.items[] | "\(.number)\t\(.state)"' >> "$out" || echo "FAIL $t" >&2
  sleep 2.2
done
sort -n -u "$out" -o "$out"
