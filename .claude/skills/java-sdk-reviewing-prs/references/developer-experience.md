# Developer experience

The angle that reads the change as the next contributor and the next caller meet it: whether its
names, places, comments and messages let a reader find, follow and extend it without asking. It
loads `java-sdk-checking-style`, which holds the Kotlin the change adds to the styleguide.

1. **Names.** Each new identifier says what it holds or does; whether it matches its neighbours is
   Consistency's.
2. **Placement.** Each declaration sits in the module and package its responsibility names (the
   package map in `README.md`), at the narrowest visibility explicit-API mode allows (`CLAUDE.md`),
   and each test beside the tests of the class it tests.
3. **Reading.** Each function does one thing a reader can follow alone, and each comment says why,
   not what. Question any added line nobody can explain.
4. **Comments and documents.** Each KDoc and comment the change falsifies is swept, with each
   sentence stating a changed meaning's old one, and each document under `docs/` and each
   `README.md` the change touches changes with it (`java-sdk-verifying-changes`). Moved code and
   divided documents take `references/developer-experience.md#moved-comments`, code crossing a
   package `references/developer-experience.md#move-keeps-what-the-package-enforced`, and a
   restructured document
   `references/developer-experience.md#restructure-accounts-for-every-sentence`.
5. **Messages.** Each new exception message and log line names what is wrong, where, and what the
   caller can do, and holds no credential (`references/robustness.md`).

The matrix is each new identifier, declaration, comment and message, by count, with the rule each
finding breaks.

## Moved code carries stale comments
`moved-comments`

- **Rule.** For a file split or a cross-package move, read each moved declaration's comment against
  its callers, and the comment heading each file a declaration moves into against what
  arrives. Grep the whole repository for every moved name, and for the new package's name used as
  an ordinary word; in-package renames and deletions take
  `references/consistency.md#renamed-names-leave-no-trace`. A divided document takes
  `references/developer-experience.md#moved-prose`.
- **Why.** Byte-identical moves shipped false comments: 8 in dexpace/morphic#1064, 4 in
  dexpace/morphic#1073, 22 in dexpace/morphic#1099. A cross-package move broke comments in files it
  never touched (dexpace/morphic#1104). A move of a function and a variable into a package left its
  doc saying it holds only constants (dexpace/morphic#1540).
- **Probe.** `git diff --name-only --diff-filter=AMR "$main"...HEAD -- '*.kt'` names each file
  that gained code, a move included; read the comments heading each one.

## A move across packages keeps what the old package enforced
`move-keeps-what-the-package-enforced`

- **Rule.** For each declaration crossing a package or module boundary, list what the old place's
  `private` and `internal` members made impossible for code now sharing its place: each comment the
  move deletes or rewrites saying "only through", "private", "internal" or "cannot" names one.
  Plant a write bypassing each; one no test refuses gets a test, or a type keeping it by
  construction.
- **Why.** dexpace/morphic#1650 moved a field into the package of its one writer, deleting a comment
  saying a caller writes it only through one function; a write skipping it, and a fresh read set
  per operation, passed every test until a review planted past the defects the PR listed
  (dexpace/morphic#1651).
- **Probe.** `git diff "$main"...HEAD | grep -nE '^-[[:space:]]*(//|\*).*(only through|private|internal|cannot)'`
  lists the deleted comments, each read beside its plant.

## Moved prose leans on what stayed behind
`moved-prose`

- **Rule.** After a document or table is divided across files, read each sentence and cell that
  leaned on a neighbour now elsewhere, each citation into a divided document for what it cites, and
  each rewrapped paragraph for a line opening with block markup. A comparison with the original
  cannot object: the text matches.
- **Why.** A table kept cells reading "the same" of a column it had lost, citations outlived the
  read-throughs they named, and a reflowed line rendered as a list, all past word and link checks
  (dexpace/morphic#1179, dexpace/morphic#1184).
- **Probe.** `git grep -nwE 'the same|there|too|also' -- <files>`, each section's first line for a
  pronoun, `git show <rev>:<cited file> | grep -c <name>` for each name cited, and
  `awk 'FNR==1{p="";c=0;f=($0=="---")} f{if(FNR>1&&$0=="---")f=0;next}/^\040{0,3}(\140{3}|~{3})/{c=!c;p="";next}c{next} p ~ /^[[:alpha:]]/ && /^ {0,3}([-*] |[0-9]+\. |>|#+ |-+ *$|=+ *$)/{print FILENAME":"FNR} {p=$0}' <files>`.

## A restructured document accounts for every sentence it held
`restructure-accounts-for-every-sentence`

- **Rule.** When a change restructures a document, such as a skill split into references, account
  for each sentence of the old text, the prose between rules as well as the rules: moved, reworded
  or dropped with a reason the PR states. A comparison of the rules alone passes a dropped sentence
  of prose.
- **Why.** The review skill's split moved its rules word for word, and a second round found the old
  `SKILL.md`'s sentence on deliberate oddities with no home (dexpace/morphic#1522).
- **Probe.** For each sentence of the old file, `git grep -F` a phrase of it in the new tree, and
  name each one missing.
