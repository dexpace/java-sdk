# Contract

The angle that reads the change from outside, as each consumer meets it: the public and protected
declarations of each published module, their binary compatibility, the Java caller's view of them,
the SPIs a third party implements (`HttpClient` in
`sdk-core/src/main/kotlin/org/dexpace/sdk/core/client/HttpClient.kt`, `AsyncHttpClient`,
`IoProvider`, `Serde`), `ServiceLoader` registration, the consumer shrink rules, and each module's
JVM target. Each changes on purpose or not at all. It loads `java-sdk-changing-the-public-api` and
`java-sdk-shipping-prs`.

1. Diff each module's `<module>/api/<module>.api` between `$main` and the head, and read each
   removed line by its class, name and descriptor
   (`.claude/skills/java-sdk-changing-the-public-api/references/api-lessons.md#lost-signature-read-by-class`):
   a lost signature is a break, marked by `!` and a Breaking section (`CLAUDE.md`). An unchanged
   dump beside a changed signature is checked as `CLAUDE.md`'s "A regeneration that changes
   nothing" says.
2. Read each member a published interface or abstract class gains, directly or through a supertype,
   by `.claude/skills/java-sdk-changing-the-public-api/references/api-lessons.md#abstract-member-breaks-implementers`,
   and each default or nullability the change moves on an SPI from a caller's side and an
   implementer's.
3. Call each new or changed public declaration from a Java source: its overloads
   (`@JvmOverloads`), statics (`@JvmStatic`), names an `internal` mangles (`@JvmSynthetic`),
   nullability, and the checked exceptions a Java caller must catch.
4. Run each input the change newly refuses on `$main`
   (`references/contract.md#refusal-regression`), send each input whose request it can alter to a
   `mockwebserver3` server on both trees
   (`.claude/skills/java-sdk-changing-the-public-api/references/api-lessons.md#request-change-is-a-break`),
   and give a new entry point each combination its sibling refuses: the sync and async forms, the
   two transports, a builder and its `newBuilder()`.
5. Read a Java-8 module's class files for major version 52 (`javap -v <class> | grep major`), and a
   module whose target moved for all three overrides `CLAUDE.md` names.
6. Hold each service registration the change adds or moves
   (`sdk-io-okio3/src/main/resources/META-INF/services/org.dexpace.sdk.core.io.IoProvider` is one)
   to the class it names, and each class reached by reflection or `ServiceLoader` to the module's
   consumer rules (`sdk-io-okio3/src/main/resources/META-INF/proguard/sdk-io-okio3.pro` is one),
   which `sdk-shrink-test` checks under R8.

The matrix is each surface with its diff on both trees and where the PR states it.

## A refusal test can enshrine a regression
`refusal-regression`

- **Rule.** Run every input a change newly refuses, such as a header value, a URL or a builder
  option a validation now throws on, on `$main`. Accepted there and refused on the head is a
  regression unless the PR states it as a break
  (`.claude/skills/java-sdk-changing-the-public-api/references/api-lessons.md#behaviour-break-needs-bang`)
  or, for a security fix, in its Summary with an opt-out or alternative
  (`.claude/skills/java-sdk-changing-the-public-api/references/api-lessons.md#refusal-names-an-opt-out`).
- **Why.** An over-broad refusal was pinned by the PR's own unit test and passed several rounds
  (dexpace/morphic#763).
- **Probe.** For each newly refused input, the report gives `$main`'s result beside the head's, and
  the PR sentence that makes each difference deliberate.
