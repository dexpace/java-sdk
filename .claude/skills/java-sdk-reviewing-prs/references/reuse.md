# Reuse and maintainability

The angle that asks whether the change writes code someone else could maintain, as every line the
repository owns is one more to keep: anything the tree, the JDK, the Kotlin standard library or a
library a module already depends on holds, anything written twice, and anything written in a module
that another already owns. It loads `java-sdk-designing-code`, whose rules decide when sites share
one implementation and where code lives.

1. Search for what each addition already has (`references/reuse.md#mechanism-exists`), and for a
   library that could own each piece that is not the SDK's concern, where the module's
   dependencies admit one: `sdk-core` admits none beyond SLF4J (`CLAUDE.md`), and an adapter
   module, the library it adapts.
2. For each behaviour two sites share, such as the sync and async paths of a plugin or hook, the
   main and side pipelines, or the two transports, weigh one implementation against two, by whether
   the sites mean the same thing (`java-sdk-designing-code`).
3. Hold each piece the change writes in `sdk-core` to its layer (`CLAUDE.md`, "Architecture — Big
   Picture"): no concrete I/O, transport or codec there.

A finding names each copy or library, the one kept and where the shared form lives. The matrix is
each addition with what each search returned.

## A new helper, check, walk, algorithm or fixture may already exist
`mechanism-exists`

- **Rule.** For each helper, check, walk, algorithm or test fixture the change adds, search for one
  that already answers it: in the JDK, the Kotlin standard library and the module's dependencies,
  then in the tree, by the concept's vocabulary across main and test sources, by bodies alike once
  renamed, and by comments saying "mirrors" or "as X does". Search the change's own hunks against
  one another the same way. Each copy found is a finding: call the one, or say why the two stay
  apart.
- **Why.** A new census duplicated a golden file CI already held (dexpace/morphic#1005). Three
  hoisters differed in three inputs, so dexpace/morphic#147's missing constraints were fixed in
  each (dexpace/morphic#834).
- **Probe.** The report names each search and its hits, such as
  `git grep -n -i '<concept>' -- '*.kt'`.
