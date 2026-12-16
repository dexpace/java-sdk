# design-r1 — completeness-traceability

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (concurrently edited; every edit made
with small anchors, re-read first). Base `a204323`. Binding scope direction applied: all of #552 in this PR.

## Matrix (rows = sections/components; columns = checks)

| Row | Traceability (verdict + SD + test) | Decisions stated as made / one result | Claims (counts, commands, cross-refs) | Process (base, re-search, closing, out-of-scope, prose) |
|---|---|---|---|---|
| Header / revision facts | n/a | n/a | issue fixed: pathspec `'sdk-*/src/main'` matches nothing | base recorded: ok |
| §1.1 scope | issue fixed: #552 work missing; override sentence added | ok | ok | ok |
| §1.2 groups | issues fixed: #346/#347/#353/#396/#479/#420/#467 left open; #458/#468/#469 remainders undesigned; moot handling inconsistent; #446/#447/#445 shape differences unstated | ok after fix | ok | closing plan now consistent with closing-issues.md |
| §1.3 the 184 | issue fixed: 120 of 184 named nowhere; relevant ones (on changed symbols) now have verdicts; moot bugs vs non-bugs split | ok | nit fixed: "90-odd" count without command | unreached: per-issue rows for the rest live in the issue ledger, which does not exist yet |
| §1.4 out of scope | issue fixed: blockers (#474, #449, #457, #464) added; stale #467 row removed | ok | ok | each row says where it is stated: ok |
| §2 measurements | ok | n/a | nit fixed: §2.2 57/335 and 87/549 had no command (re-derived: match) | ok |
| §3 changes | issue fixed: rows 31–32 (names, scope) added | ok | cross-refs resolve (script) | ok |
| SD-1…SD-4 | issue fixed: slices/owners lacked the #552 work | ok | ok | ok |
| SD-10, SD-11 | issue fixed: packages and collision plan updated for SD-100/103 | ok (rejected alt. added) | ok | ok |
| SD-29 | issue fixed: #221 "stays open" contradicted #458's remainder | ok | ok | ok |
| SD-58 | nit fixed: evidence command used the empty pathspec (re-run: claim holds, exit 1) | refusal path stated | ok | ok |
| SD-69 | issue fixed: #263 / OBS-32 unit unsettled; refusal path for #366 | ok | ok | ok |
| SD-90/91/92/94/97/98 | issue fixed: SD-98 undesigned; SD-92 rewritten (4 outcomes); SD-97 #326 | ok | ok | ok |
| §4.15 SD-99…SD-107 (new) | each: symbols, change, test, slice | each with Rejected + Evidence | probes: JDK body-close (11.0.33/21.0.13), OTel 1.69.0 class major 52, BCV 0.16.3, counts with commands | blockers named precisely |
| §5 modules/types | issue fixed: otel module, internal tier, jdkhttp JDK 21 | ok | ok | ok |
| §6.1, §6.3, §6.4 code blocks | issue fixed: rename `HttpTransport`, nested `HttpPipeline.Builder`, `RequestOptions` config methods | ok | ok | ok |
| §6.18 (new) | added | ok | ok | ok |
| §7 deletions/moves, §7.3 sweep | issue fixed: rows for #552 work; nit fixed: `<names>` placeholder counts replaced by runnable command + re-derived counts | ok | ok | ok |
| §8.1–8.3 | issue fixed: breaking and behaviour rows for #552 work | ok | ok | ok |
| §9.1–9.2 | issue fixed: CFG/SEAM-29/TRANSPORT-37, docs/io.md, README | ok | unreached: 168/145/86 split derives from the spec ledger (absent) | ok |
| §10.1/10.3/10.5/10.6/10.7 | issue fixed: tests for #552 work, contract rows, folded bugs, mutations, gates | ok | ok | ok |
| §11, §12 | issue fixed: risks; re-search terms for the new scope added and run (0 new issues) | ok | ok | dated re-search recorded |
| Appendix A.1–A.4 | checked D1–D53 → A.1 1–53, C1–C27 → A.2 1–27, r3's 17 contradictions → A.3 (all 17), r4b G1–G6/C1–C20 → A.4/§1.2; nits fixed in two A.4 rows | ok | ok | ok |
| Appendix A.5/A.6 (new) | #552 scope map; #525–#549 → SD, section, tests | ok | ok | ok |

## Findings (all fixed unless stated)

1. issue — §1.1/§1.2/§4: the binding scope direction (all #552 in one PR) was not met: #346, #347, #353, #396, #479,
   #420 item 4, #467's remainder, and #458/#468/#469/#470/#453/#455 remainders undesigned. Fixed: SD-98 rewritten;
   new §4.15 SD-99–SD-107; §1.1 override sentence; §1.2/§1.4/§6.18/§7/§8/§9/§10/§11/§12/A.5 updated. Blockers stated:
   #464 (Digest, maintainer), #474 (`slice`, `underlying`), #449 (`errors` package), #457 (publishing the TCK and the
   OTel module). Declines recorded: #448, #459, #463 wrapper, #470 `Builder<T>` (SEAM-29).
2. issue — SD-29: "#221 stays open" while #458's remainder asks for a body-read bound; JDK body reads unbounded.
   Fixed by SD-104 (probe: closing the JDK body stream wakes a blocked read at 508/513 ms on 11.0.33/21.0.13).
3. issue — SD-92/§1.3: moot bugs of §1.2 closed by keyword but §1.3's moot bugs (#234, #238 high) by comment; fixed
   with one rule (bugs: keyword; non-bugs: not-planned comment, as #552 §3 did).
4. issue — §1.3: 120 of the 184 named nowhere; those on symbols this PR changes now have verdicts (new table), plus
   #476 (zero-read spin in loops SD-28 adds), #291 (parse throws under SD-98), #263 (moot by SD-69).
5. issue — reconciliations with other reviewers: #297 and #260 are class-2 constraints (their SDs); #503 stays open
   (only the contract subclass runs on JDK 21); SD-101's `AuthorizationHeader.toString` must redact (#303).
6. nit — pathspec `'sdk-*/src/main'` matches no file (git 2.43: `git grep`/`git diff` print nothing); fixed at the
   revision facts, SD-58 and §7.3 (re-derived: 45 comment lines in 20 files; per-doc counts replaced).
7. nit — §2.2 counts without a runnable command; derivation stated (re-derived 57/335, 87/549 — match).
8. nit — #445/#446/#447 close with shapes other than their Directions; now stated (closing-issue-met-at-its-site).
9. issue — no trace from #525–#549 to decisions/tests; Appendix A.6 added.

Decisions marked needs maintainer confirmation (new): SD-98's deletion of the process-wide `Configuration` slot
(reverses CFG-13 and the documented leak-detection route).

## Unreached cells
- The 184's per-issue rows and the 399-row spec split: both live in companion ledgers that are not yet written.
- BCV behaviour of `nonPublicMarkers` on file facades: not probed; SD-99 adds `ignoredPackages` too.
