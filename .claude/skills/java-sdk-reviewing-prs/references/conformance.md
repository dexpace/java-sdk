# Conformance

The angle that holds the change to `docs/product-spec.md`, which is normative over the code
(`CLAUDE.md`, "The spec is in charge"): each behaviour the change touches meets every requirement it
falls under, by ID, at every position and in every spelling that requirement covers, and meets the
external text a requirement defers to. Where an issue records a contradiction between requirements,
or between one and the code or the standard it cites, the issue decides until the spec is fixed
(#338 lists those found when the spec landed). It loads `java-sdk-verifying-changes`.

1. List the requirements each touched behaviour falls under: grep the spec by its subsystem's prefix
   (`grep -n 'RETRY-' docs/product-spec.md`) and by the behaviour's own words, read each hit's
   section whole, and follow each requirement it cites by ID.
2. Search the tracker for each requirement's ID
   (`gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "<ID>"`); a recorded
   contradiction or decision decides that requirement's cell.
3. Run each requirement's *Conformance:* clause on the head and on `$main`, as a probe or a scratch
   test, over every case its text names: each method, status, header spelling, body kind, sync and
   async path, and transport it covers. A **MUST** that fails is an `issue:`; a **SHOULD** the
   change departs from is one unless the departure is deliberate and documented where the next
   reader reaches it.
4. Where a requirement defers to an external text (RFC 9110, RFC 7235, RFC 7616 and RFC 7617,
   RFC 3986, RFC 6454, the WHATWG Server-Sent Events grammar), read the section it names and probe
   the cases that text adds: each spelling it allows (case, whitespace, quoting, an empty or
   repeated value) and each it forbids.
5. A change that alters a requirement's behaviour amends the requirement in the same PR, and one
   that breaks takes `!` (`CLAUDE.md`); a behaviour the change adds that no requirement covers is
   named in the report, and each sentence the change writes in the spec takes
   `references/claims-and-process.md#normative-sentence-probed`.

The matrix is each requirement by ID with every case its text and its cited standard name, and each
case's result on both trees.
