# Derive, never maintain

A hand-kept copy of a count, list or fact drifts silently; derive it from its source and hold the
two together both ways.

## Keep hand-maintained counts and issue states out of prose
`no-maintained-counts-or-state-in-prose`

- **Rule.** By `CLAUDE.md`'s "Derive counts; never maintain them", a comment or doc states no count
  of fields, cases, modules or rules, nor an issue's state, unless a command beside it derives it or
  a revision pins it. Name members or mechanisms instead, with no count beside the list. For a
  code-defined set, state what decides membership, not a copy.
- **Why.** Each such count went stale silently ("thirteen" internal packages when there were
  fourteen, "one of the two" policies after a third merged), and no test reads prose
  (dexpace/morphic#301, dexpace/morphic#119).
- **Probe.** `git diff origin/main...HEAD | grep -niE '^\+(.*[^[:alnum:]_])?(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|hundred|[0-9]+)([^[:alnum:]_]|$)'`
  over comments and docs; derive or delete each hit. With `(^|[^[:alnum:]_])` for the `^\+`
  prefix, run it over `git log --format=%B origin/main..HEAD` for what a default squash pastes: fix
  false counts in the squash body at merge (dexpace/morphic#1162).

## Derive a list that mirrors code, or hold it to the code both ways
`derive-lists-from-their-source`

- **Rule.** A hand-written list of fields, steps, modules, kinds or keys mirroring a type graph, a
  writer or the tree is derived from it (reflection, the writer's own result) or held to it by a
  test failing both ways. A completeness test reads declarations, a test claiming "the only X"
  enumerates every X, and a parse discovering targets cross-checks an independent count.
- **Why.** A hand-written reference-field list drifted behind the model it mirrored, and an
  announcement predicate restated a writer's construct list without parameters, so new members went
  unchecked with the suite green (dexpace/morphic#119, dexpace/morphic#382).
  `DigestAlgorithm.parse` previously restated each constant in a `when` (#358).
- **Probe.** Add a member to the source without touching the list and confirm a test reddens; remove
  one from the list and confirm the same.

## Derive inventories in docs from the tree
`derive-inventories-from-the-tree`

- **Rule.** Prose listing modules, packages, docs, allowlists or implemented features is derived
  from the tree, `settings.gradle.kts` or the checker's body, marks planned items as planned, and
  is fixed in the same change that moves what it lists, in every document that states it.
- **Why.** Layout prose omitted real packages and listed unbuilt passes as present, the layout
  tables in three documents drifted apart, and a pre-flight list omitted the coverage gate
  (dexpace/morphic#301, dexpace/morphic#837, dexpace/morphic#227).
- **Probe.** Diff each list against `git ls-files '*/src/main/*.kt' | xargs -n1 dirname | sort -u`,
  `git ls-files 'docs/*.md'` and the `include` lines of `settings.gradle.kts`.

## Point at the one definition instead of restating it
`single-source-no-restatement`

- **Rule.** A fact with one definition (a version in `gradle/libs.versions.toml`, a requirement in
  `docs/product-spec.md`, a coverage result, a rationale beside its mechanism) is linked, generated
  or referenced, never copied. The same sentence twice in one comment is also a defect.
- **Why.** A README's language version and badge disagreed with the version file they copied, a
  hard-coded 100% badge could never go red, and duplicated rationales diverged between files
  (dexpace/morphic#760, dexpace/morphic#324), as `README.md`'s versions did here (`CLAUDE.md`,
  "Derive counts; never maintain them"); `sdk-example` and `sdk-shrink-test` restated the group and
  version `gradle.properties` sets (#437).
- **Probe.** For each version, metric or rationale the diff adds, `git grep` the same fact elsewhere
  and replace the copy with a pointer.
