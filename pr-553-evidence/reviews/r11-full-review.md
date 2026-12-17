# Round 11 Review (design-r11 / plan-r8) — PR #553 (`c543c00`)

- **PR:** `dexpace/java-sdk#553` (`docs: add the pipeline plugins system design and build plan`, draft, `MERGEABLE`)
- **Range reviewed:** `b7aa946..c543c00` (`later-rounds-read-what-moved`, deep into every edited hunk and broad across all four documents, PR body, shipping rules, and CI)
- **Head:** `c543c00d5765fd6e42877b5c66495c79ef82578e`
- **Base / `origin/main`:** `d83be597bd15f85c9032c07412f6e7cb12f690ab` (confirmed live via `gh api repos/dexpace/java-sdk/commits/main --jq .sha`; clean `git merge-tree`)
- **CI (`ci.yml`, `pull_request` on `c543c00d5765fd6e42877b5c66495c79ef82578e`):** Run `50073528376` — `in_progress` (conclusion `""`) at single check (not polled)
- **Verdict:** **1 `issue:`**, **0 `nit:`**, **0 `question:`**, **0 `suggestion:`**

## Loaded Skills

- `CLAUDE.md`
- `java-sdk-reviewing-prs` (`SKILL.md`, `references/later-rounds.md`, `references/claims-and-process.md`, plus rule summaries of `correctness.md`, `conformance.md`, `concurrency.md`, `robustness.md`, `contract.md`, `design.md`, `reuse.md`, `testing.md`, `performance.md`, `developer-experience.md`, `consistency.md`)
- `java-sdk-planning-work` (`SKILL.md`, `references/large-changes.md`)
- `java-sdk-shipping-prs` (`SKILL.md`, `scripts/subjects.py`)
- `java-sdk-changing-the-public-api` (`SKILL.md`)
- `java-sdk-designing-code` (`SKILL.md`)
- `java-sdk-checking-style` (`SKILL.md`)
- `java-sdk-verifying-changes` (`SKILL.md`)

All skills helped structure the round (in particular `later-rounds-read-what-moved`, `changed-decision-updates-every-record`, and `one-owner-per-shared-fact` surfaced the finding below); no flaws were found in the loaded skills.

---

## Findings

### 1. `issue:` `#223` stays misassigned to S6 `J3` (contradicting `T1`'s `RETRY-34`) and `#223`/`#238`/`#265` are missing from Plan `§3.5`'s S6 row

- **Angles:** `consistency`, `claims-and-process` (planning)
- **Broken rules:** `java-sdk-planning-work/references/large-changes.md#changed-decision-updates-every-record`, `java-sdk-planning-work/references/large-changes.md#one-owner-per-shared-fact`, Plan `§3.4` rule 2 (`implementation-plan.md:579`), Plan `§3.5`'s stated invariant (`implementation-plan.md:606–610`)
- **Files and lines:**
  - `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md:616` (`§3.5`, `S6` row)
  - `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md:821` (`S6 J3`, edited in `c543c00`)
  - Cross-checked against `implementation-plan.md:798` (`S6 T1`), `implementation-plan.md:619` (`§3.5`, `S9, code deleted`), `docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md:298,299,317,320`, `docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md:518`, and `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md:3249,4257–4258,4277`.
- **Evidence (command & output):**
  1. `git diff b7aa946 c543c00 -- docs/superpowers/plans/` changed `S6 J3` (`:821`) from `the #222/#223/#238/#265 rows` to `the #223/#238/#265 rows`, citing that `T1` owns `#222` per `§3.5`.
  2. `#223` has the **exact same `T1` ownership** as `#222`:
     - `issue-ledger.md:299`: Proof is `` `RetryTest`'s trail row ``.
     - `spec-ledger.md:518`: `RETRY-34` cites `SD-55 (#222, #223)` and mandates both the suppressed trail (`#223`) and skipping the surfaced instance (`#222`).
     - `implementation-plan.md:798`: `S6 T1` builds `RetryTest` and applies `RETRY-34` (`RETRY-1, 2, 4…7, 12, 15, 20…26, 30, 34…36, …`). `#223`'s trail row requires no other S6 plugin, so leaving it in `J3` breaks Plan `§3.4` rule 2 ("lands with the test that drives its conformance note, in the first commit where that test can be written whole").
  3. Auditing all 24 issues in `§3.5`'s `S9, code deleted` row (`implementation-plan.md:619`) against `issue-ledger.md`'s Proof column shows 15 issues with a successor test in their Proof column:
     - 12 of 15 appear in **both** their proof-writing slice (`S4`, `S5`, or `S6`) and `S9, code deleted` — including the other `RetryRecovery` issues `#316`, `#317`, `#318` in `S6 (T1)` and `S9 (2)`, plus `#219`, `#247`, `#252`, `#259`, `#279`, `#281`, `#285`, `#320`, `#487`.
     - **Only `#223`, `#238`, and `#265`** are absent from `§3.5`'s `S6` row (`:616`), even though `S6 J3` (`:821`) claims them and delegates base reproductions to `§3.5` (`reproductions at base for every issue S6 closes (§3.5)`).
  4. In addition, `J3`'s wording (`§10.5's named rows for #228, #244, #246, the #223/#238/#265 rows`) sits next to `§10.5`'s named rows even though `#265` has no row in `system-design.md` `§10.5` (only in `issue-ledger.md:320` and `§6.8` line 3249; its proof needs only S4's `onResponse` hooks + Retry, whereas `#238` genuinely needs Auth + Idempotency + Retry in `J3`).
- **Disproof attempted:** Checked whether `#223/#238/#265` appear in S6's Goal (no — Goal delegates to `§3.5`), whether `RetryRecovery` issues are intentionally S9-only in `§3.5` (disproved by `#316`, `#317`, `#318`, which appear in both `S6 (T1)` and `S9 (2)`), and whether being probed in `§B.19` exempts them (disproved — all 12 other dual-listed issues are also probed in `§B.19`). Note that `#234` and `#325` (deleted in S8 `D1`/`D4`, not S9) were checked and confirmed clean.
- **Smallest fix removing the class:**
  1. In `implementation-plan.md:616` (`§3.5`, `S6` row): add `#223` to `(T1)`, add `#238` to `(J3)`, and place `#265` in whichever single commit owns its `RetryTest` `onResponse`-hook row (`T1` — since S4 commit 8 provides `onResponse` hooks — or `J3`).
  2. In `implementation-plan.md:821` (`S6 J3`): remove `#223` (owned by `T1` alongside `#222` and `RETRY-34`), keep `#238` (with `§10.5`'s named rows), and keep `#265` (as `RetryTest`'s `#265` row) only if `§3.5` assigns `#265` to `J3`.

---

## Angle & Cell Matrix

| Angle | Scope / Cells Checked | Result |
|---|---|---|
| `correctness` | Traced all 7 inputs on `PAGE-37` (`spec-ledger.md:935`) + post-strip origin-less `https://u@x:S3CR3T@bücher.example/p2`; traced all 5 response-source classes on `§8.3` `SseStream` row (`system-design.md:3876`) | Clean on both `PAGE-37` and `§8.3` |
| `conformance` | Cross-checked `PAGE-37` against `PAGE-19`, `PAGE-23`, `TRUST-1`, `TRUST-9`, `SD-40`, `SD-41`, `SD-44`, `SD-59`, `§8.3`, `§10.5`, `§10.6`, Plan S8 P1; cross-checked `§8.3` against `SD-18`, `SD-27`, `SD-83`, `SD-105`, `SSE-31`, `SSE-32`, `TRANSPORT-33`, `SEAM-13`, `CALL-3` | Clean |
| `concurrency` | Verified `SseStream` cross-thread close abort-handle rules on `Call.NONE` (direct + fast path 1) vs non-empty `Call` (`SD-18`, `SD-27`, `SD-83`, `SD-105`, `SSE-31`, `CALL-3`) | Clean |
| `robustness` | Verified credential hygiene & userinfo stripping across all hostile inputs (`https://u@x:S3CR3T@A/p2`, `https://é@A/p2`, `https://u:p@A/p2`, `https://u@x:S3CR3T@B/p2`, `https://B\@A/p2`, cross-origin B, `file:`) | Clean |
| `contract` | Docs-only PR (no production code or `.api` changes); verified `§8.3` behaviour-break row accurately describes `Call.NONE` vs non-empty call for third-party and reference transports | Clean |
| `design` | Verified single-source origin/userinfo/abort-handle mechanisms across `SD-18`, `SD-27`, `SD-40`, `SD-41`, `SD-44`, `SD-59`, `SD-83`, `SD-105` | Clean |
| `reuse` | Settled: docs-only diff (`b7aa946..c543c00` edits 3 table rows and adds `r10-full-review.md`); no new helper or production code | N/A (settled) |
| `testing` | Verified S8 P1 plants (`§10.6`) and S6 `T1`/`J3` test & plant ownership | 1 `issue:` (`#223` in `J3` vs `T1` `RETRY-34`; `#223`/`#238`/`#265` absent from `§3.5` S6) |
| `performance` | Verified fast path 1 (`SD-18`, `Call.NONE`) consistency with `§8.3` `SseStream` row | Clean |
| `developer-experience` | Verified line widths (0 added >120-char prose lines; 3 edited lines are markdown tables), markdown tables (0 broken across all 4 docs), clarity of `PAGE-37` and `§8.3` edits | Clean |
| `consistency` | Broad sweep of `PAGE-37`, `pipeline call` (0 hits remaining), `SSE-31`, and all 24 `S9, code deleted` issues against `§3.5` and `issue-ledger.md` | 1 `issue:` (above) |
| `claims-and-process` | Re-verified all Spec Ledger `§5` counts (458 = 171/168/117/2; 19/19 prefixes; 119 new; 666 Appendix C; 27 contradictions), Plan `§3.4` (406/406 exact), Plan `§3.5` (137/137 union), `subjects.py` (2 disclosed pushed commits `eaee5f7`/`89ee3e6`; `c543c00` 55 chars; title+`(#553)` 66 chars), PR #553 body (0 labels, 0 leaks, accurate against `c543c00`), `main` SHA (`d83be59`), clean merge-tree, open PRs (only #553), 0 session-artifact leaks in the 4 docs and `c543c00`, CI run `50073528376` (`in_progress`) | 1 `issue:` (`§3.5` S6 row vs `J3` claim); all shipping/count/leak checks clean |

### Cell 1.1 Input Verification Table (`PAGE-37`)

| Input (initial page on `https://A/p1`) | `PAGE-19` / `SD-59` | Paginator (`PAGE-23`/`PAGE-37`/`SD-44`) | Pipeline under anchor `A` (`TRUST-1`/`TRUST-9`/`SD-40`/`SD-41`) | Consistent across all docs? |
|---|---|---|---|---|
| `https://u@x:S3CR3T@A/p2` | Valid after strip (`A`) | No pre-strip origin → drops built-in secret headers + userinfo → `https://A/p2` | Post-strip origin `A` matches anchor → trusted (Auth & other registered secrets kept) | Yes (`PAGE-37`, `§8.3`, `§10.5`, `SD-44`, `SD-59`) |
| `https://é@A/p2` | Valid (`URI` accepts non-ASCII userinfo) | No pre-strip origin (`é` outside RFC 3986) → drops built-in secret headers + userinfo → `https://A/p2` (lambda sees no `Authorization`) | Post-strip origin `A` matches anchor → trusted | Yes (`PAGE-37`, `§10.5`, `§10.6`, S8 P1) |
| `https://u:p@A/p2` | Valid | Pre-strip origin `A` == initial → keeps template headers & URL (no transport sends userinfo on wire) | Origin `A` matches anchor → trusted (`TRUST-4`) | Yes (`PAGE-23`, `PAGE-37`, `TRUST-1`, `SD-44`, `SD-59`) |
| `https://u@x:S3CR3T@B/p2` | Valid after strip (`B`) | No pre-strip origin → drops built-in secret headers + userinfo → `https://B/p2` | Post-strip origin `B` != anchor `A` → untrusted (Auth skips, secret check strips all registered secrets) | Yes (`PAGE-37`, `§10.5`, `TRUST-9`) |
| `https://B\@A/p2` | `URI` rejects `\` → unresolvable | Stream ends, no request sent | Never sent | Yes (`PAGE-19`, `SD-59`, `§8.3`, `§10.5`) |
| `https://B/p2` (cross-origin) | Valid | Origin `B` != `A` → drops built-in secret headers + userinfo, keeps `Accept` | Origin `B` != anchor `A` → untrusted, credential-free, walk continues | Yes (`PAGE-23`, `PAGE-37`, `TRUST-9`, `§10.5`) |
| `file:///etc/hosts` | Non-`http(s)` scheme | Stream ends, no request sent | Never sent | Yes (`PAGE-19`, `PAGE-37`, `SD-44`, `§10.5`) |
| `https://u@x:S3CR3T@bücher.example/p2` | Valid on OkHttp (`canSend` true) | No pre-strip origin → drops built-in secret headers + userinfo → `https://bücher.example/p2` | Stripped URL still has no origin → untrusted, credential-free | Yes (`PAGE-37` "or none", `SD-40`, `SD-59`) |

## Unreached Cells

- **CI final conclusion on `c543c00`:** Run `50073528376` was `in_progress` at the single permitted check (per instructions, not polled).
