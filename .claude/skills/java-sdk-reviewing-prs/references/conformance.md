# Conformance

The angle that holds the change to `docs/product-spec.md`, with the authority and the exceptions
`CLAUDE.md`'s "The spec is in charge" gives it: each behaviour the change touches meets every
requirement it falls under, by ID, at every position and in every spelling that requirement covers,
and meets each external text the requirement names. It loads `java-sdk-verifying-changes`.

1. List the requirements each touched behaviour falls under: grep the spec by its subsystem's prefix
   (`grep -n 'RETRY-' docs/product-spec.md`) and by the behaviour's own words, read each hit's
   section whole, and follow each requirement it cites by ID.
2. Search the tracker for each requirement's ID, quoted so GitHub matches it whole
   (`gh issue list -R dexpace/java-sdk --state all --limit 1000 --search '"<ID>"'`); a recorded
   contradiction or decision decides that requirement's cell.
3. Run each requirement's *Conformance:* clause on the head and on `$main`, as a probe or a scratch
   test, over every case its text names: each method, status, header spelling, body kind, sync and
   async path, and transport it covers. A **MUST** that fails is an `issue:`; a **SHOULD** the
   change departs from is one unless the departure is deliberate and documented where the next
   reader reaches it.
4. Where a requirement defers to an external text, read the section it names and probe the cases
   that text adds: each spelling it allows (case, whitespace, quoting, an empty or repeated value)
   and each it forbids.
   `grep -noE 'RFC[ -]?[0-9]+|WHATWG|W3C|ISO-[0-9]+|OpenTelemetry|UCUM' docs/product-spec.md` lists
   the external texts the spec names, each on its line. What the SDK sends or reads takes
   `references/conformance.md#wire-rule-through-every-library` and
   `references/conformance.md#wire-rule-read-back`.
5. A behaviour change amends its requirement as `CLAUDE.md` says. A behaviour the change adds that
   no requirement covers is named in the report, and each sentence the change writes in the spec
   takes `references/claims-and-process.md#normative-sentence-probed`.

The matrix is each requirement by ID with every case its text and its external texts name, and each
case's result on both trees.

## Send each specially treated wire character through every transport
`wire-rule-through-every-library`

- **Rule.** For a requirement stating what the SDK sends, list the classes each location's grammar
  treats specially: each delimiter, leading and trailing whitespace, an empty element, `.` and `..`
  segments, and characters past ASCII. Send each through every transport (`sdk-transport-okhttp`,
  `sdk-transport-jdkhttp`) against a listener printing the raw request, as `mockwebserver3` trims
  header values, holding each line to the requirement; for the receiving side, take
  `references/conformance.md#wire-rule-read-back`.
- **Why.** On dexpace/morphic#1743, a raw listener found four sending defects across three HTTP
  clients, the JDK's among them: trimmed header ends, `..` normalized, `?#` under a
  reserved-character option, and the JDK refusing `[` (dexpace/morphic#1757).
- **Probe.** Place each transport's raw request line and headers beside the requirement's rules; a
  class with no line is unreached.

## Read each specially treated wire class back through every transport
`wire-rule-read-back`

- **Rule.** For a requirement stating what the SDK reads, send each special class (header-name case,
  `charset`, a byte-order mark, empty elements, multi-value headers) from `mockwebserver3` through
  every transport and each reader the change touches, holding each decoded value to the
  requirement. Read every section of a standard the requirement cites whole, beside its neighbours.
- **Why.** On dexpace/morphic#1743, probing readers found three divergences (header-name case, an
  ISO-8859-1 `charset`, a UTF-8 byte-order mark), and reading cited sections whole found
  split-after-decode and `Set-Cookie` joining (dexpace/morphic#1757).
- **Probe.** List each transport's decoded value beside the requirement's rule, and each cited
  section read whole.
