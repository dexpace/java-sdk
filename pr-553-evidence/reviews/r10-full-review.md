# Round 10 Review Report (design-r10 / plan-r7) — PR #553

- **PR:** `dexpace/java-sdk#553` (`docs: add the pipeline plugins system design and build plan`)
- **Range reviewed:** `eb6fc0e..b7aa946` (Round 9 fix commit `e8e8527` + merge of `origin/main` `d83be59` into `b7aa946`) plus PR #553 body and shipping checks (`later-rounds-read-what-moved`)
- **Worktree:** `/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/de6944ae-a2d1-483a-841e-5f27d7ad09cb/scratch/r10/reader` (`HEAD = b7aa94699c54f409b15a55327a6f447889c670ad`, `origin/main = d83be597bd15f85c9032c07412f6e7cb12f690ab`)
- **CI gate (`b7aa94699c54f409b15a55327a6f447889c670ad`):** `completed` / `success` (`ci.yml`, `pull_request`, run `50071499514`)
- **Verdict:** **NOT CLEAN** — **1 `issue:`**, **2 `nit:`**, **0 `question:`**, **0 `suggestion:`**, **0 unreached cells**.

## Loaded skills and references (`round-names-loaded-skills`)

- `CLAUDE.md`
- `.claude/skills/java-sdk-reviewing-prs/SKILL.md` + `references/{later-rounds,correctness,conformance,concurrency,robustness,contract,design,reuse,testing,performance,developer-experience,consistency,claims-and-process}.md`
- `.claude/skills/java-sdk-planning-work/SKILL.md` + `references/large-changes.md`
- `.claude/skills/java-sdk-shipping-prs/SKILL.md`
- `.claude/skills/java-sdk-changing-the-public-api/SKILL.md`
- `.claude/skills/java-sdk-designing-code/SKILL.md`
- `.claude/skills/java-sdk-checking-style/SKILL.md`
- `.claude/skills/java-sdk-verifying-changes/SKILL.md`

---

## Findings

### 1. `issue:` (`conformance`, `consistency`) — `PAGE-37` contradicts `SD-59`, `§8.3`, and `§10.5` on origin-less paginator links whose userinfo is stripped

- **Location:** `docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md:935` (`PAGE-37`)
- **Commit:** `e8e8527` (`docs: fix canSend scheme, handle cleanup, paginator order and plan`)
- **Broken rules:** `CLAUDE.md` ("The spec is in charge"); `java-sdk-planning-work/references/large-changes.md#changed-decision-updates-every-record`; `java-sdk-reviewing-prs/references/consistency.md` item 2; `java-sdk-reviewing-prs/references/claims-and-process.md#normative-sentence-probed`.
- **Probe / witness:**
  - In `e8e8527`, the design was updated at `SD-59` (`system-design.md:1588-1590`), `§8.3` (`system-design.md:3882`), and `§10.5` (`system-design.md:4172-4179`) to specify that the paginator judges a resolved link's origin *before* stripping userinfo: on page 1 at `https://A/p1` with `Link: <https://u@x:S3CR3T@A/p2?api_key=k>; rel="next"` (or `<https://é@A/p2?api_key=k>; rel="next"`), `Origin` returns none (`TRUST-1`), so the paginator drops `Authorization`, `Proxy-Authorization`, `Cookie` and strips the userinfo, then sends `https://A/p2?api_key=k` under trust anchor `A`. Because the stripped URL's origin is `A` (trusted), `§8.3` (L3882) and `§10.5` (L4173-4179) state that it is **trusted for Auth and other registered secrets** (`Auth` stamps it and `SecretCheck` keeps `api_key=k`).
  - `PAGE-37` (`spec-ledger.md:935`), however, was not updated and still states as a **MUST**:
    > **PAGE-37 (MUST).** A page whose origin differs from the initial request's, or that has none (TRUST-1), MUST be sent credential-free: the paginator drops the built-in secret headers and userinfo itself (PAGE-23) and sends it under the initial request's origin as the trust anchor (TRUST-9), so Auth skips it and the secret check strips every other registered secret; its non-secret headers are kept and the walk continues.
  - Because `PAGE-37`'s subject is the pre-strip link (evidenced by *"the paginator drops the built-in secret headers and userinfo itself"*), its MUST asserts that `https://u@x:S3CR3T@A/p2?api_key=k` and `https://é@A/p2?api_key=k` MUST be sent credential-free with Auth skipping them and the secret check stripping `api_key=k` — the opposite of `§8.3` and `§10.5`.
  - Disproof check: `PAGE-23` (`spec-ledger.md:620`) only requires the paginator's own drop (consistent) and `TRUST-9` (`spec-ledger.md:924`) separates the anchor sentence ("cross-origin next page") from the paginator-drop sentence ("differs ... or that has none") (consistent). Only `PAGE-37` conflates them into one MUST that contradicts `§8.3`/`§10.5`.
- **Smallest convergent fix:** Reword `PAGE-37` (`spec-ledger.md:935`) to match `TRUST-9`, `§8.3`, and `§10.5`:
  > **PAGE-37 (MUST).** A page whose origin differs from the initial request's, or that has none (TRUST-1), MUST have its built-in secret headers and userinfo dropped by the paginator itself (PAGE-23), and every page MUST be sent under the initial request's origin as the trust anchor (TRUST-9), so a page whose stripped URL still has another origin or none is sent credential-free (Auth skips it and the secret check strips every other registered secret); its non-secret headers are kept and the walk continues. A next target whose scheme is not http or https ends the stream (PAGE-19).

### 2. `nit:` (`consistency`, `claims-and-process`) — `§8.3` Breaking table col 3 overstates "on a pipeline call" for `SseStream` cross-thread close

- **Location:** `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md:3876`
- **Commit:** `e8e8527`
- **Broken rules:** `CLAUDE.md` ("Zero nits, zero flaws"); `java-sdk-reviewing-prs/references/consistency.md` item 2.
- **Probe / witness:**
  - Column 3 says: *"a reference transport's response, or any from a transport that registered an abort hook on a pipeline call, ends at once (SD-83, SD-105, SSE-31)"*.
  - On an empty pipeline (`HttpPipeline.builder(t).remove(Redirect.ID).remove(Retry.ID).build().send(req)` — fast path 1, `SD-18` L606-607), `send` invokes `t.execute(request, Call.NONE)`. `Call.NONE` ignores `onAbort` (`CALL-3`), and a third-party transport cannot call `@InternalDexpaceApi` `ResponseAssembly` (`SD-105`). Thus a third-party transport that registers an abort hook still returns a response with no abort hook on a fast-path-1 pipeline call.
  - Column 1 (*"or was called on `Call.NONE`"*), `SD-83` (L1934), and `SSE-31` (`spec-ledger.md:644`) are accurate; only Column 3 is slightly overbroad.
- **Smallest convergent fix:** Replace `"on a pipeline call"` in `system-design.md:3876` with `"on a non-empty call"` (or `"on a pipeline call outside fast path 1"`).

### 3. `nit:` (`consistency`, `claims-and-process`) — Plan `§3.5` and S6 `J3` assign `#222`'s proof row to different commits (`T1` vs `J3`)

- **Location:** `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md:616` vs `:821`
- **Commit:** `e8e8527`
- **Broken rules:** `java-sdk-planning-work/references/large-changes.md#changed-decision-updates-every-record`; `java-sdk-reviewing-prs/references/consistency.md` item 2.
- **Probe / witness:**
  - `e8e8527` added `#222` to `S6` `(T1)` in `§3.5` (`implementation-plan.md:616`), whose rule (L607) states *"the commit in parentheses writes the proof the ledger's Proof column names"*. This matches `issue-ledger.md:298` (`RetryTest`'s same-instance row) and `system-design.md:3249` (`RetryTest` in `T1` already covers `"the same instance every attempt"`).
  - However, S6 `J3`'s `What it touches` column (`implementation-plan.md:821`) still lists `#222`: `§10.5's named rows for #228, #244, #246, the #222/#223/#238/#265 rows`.
- **Smallest convergent fix:** Remove `#222/` from `implementation-plan.md:821` (`the #223/#238/#265 rows`), keeping `T1` as the single owner of `#222`'s proof row.

---

## Review Matrix (All 12 Angles & All 3 Cells)

### Cell 1 — Deep diff (`eb6fc0e..b7aa946`) and broad cross-doc sweep

| Item | Probe / verification | Result |
|---|---|---|
| `Response.close()` clearing handle + `Call.hooks` (`SD-27` L863-865) | Traced races with `SseStream.close()` (`SD-83`), `Call.NONE` (`SD-105`), fast path 1 & 2 (`SD-18`), nested `asTransport()` (`SD-45`), double close, and `Call.cancel` post-delivery (`done` CAS). Marker preservation (`never the call's marker`) prevents overwriting a final abort marker; clearing handle + swapping `Call.hooks` to empty drops `H_nested -> C_inner -> H_transport` on outer close and `C_inner.hooks` on superseded inner responses. | Pass |
| `SD-27` *Rejected* 168 B vs `M24` (552 vs 384 B) vs `SD-6` (296/136 B) vs `§B.18` | Exact byte arithmetic checked: `552 - 384 = 168 B`; `536 + 16 = 552 B`; `536 - 168 = 368 B = 184 + 184 B`; `552 - 96 - 160 = 296 B`; `552 - 96 - 320 = 136 B`; all `SD-6` excesses (`24/136/88/9/48/296/136 B`) exact; 0 stale `152 B` hits across all 4 docs. | Pass |
| `JdkHttpTransport.canSend(url)` scheme check (`SD-29`, `§6.3`, `§10.3`, `§10.6`, `TRANSPORT-38`, Plan S5 c2/c3) | Disassembled JDK 21 `jdk.internal.net.http.HttpRequestBuilderImpl.checkURI` via `javap -p -c` (`Locale.US` lowercase `"http"`/`"https"`, `uri.getHost() != null`) and ran `UriProbe.java` on 23 URLs (`ftp://`, `file://`, `HTTP://`, `HTTPS://`, `_`, `%61`, `bücher`, `[fe80::1%25lo]`, 64-char label, port 65536, port 0, two-`@`, `é@`, `u:p@`, `B\@A`, empty host). Inspected both `RequestAdapter.kt` files. Plan S5 c2 covers OkHttp plant (1) and c3 covers `"its JDK plants"` (3) → all 4 `§10.6` plants covered. | Pass |
| `SSE-31` + `SD-83` + `§8.3` vs `TRANSPORT-33` (SHOULD), `SEAM-13` (SHOULD), `SSE-32`, `CALL-3`, `SD-105` | `SSE-31`, `SD-83`, `TRANSPORT-33`, `SEAM-13`, `SSE-32`, `CALL-3`, `SD-105` all mutually consistent. `§8.3` L3876 col 3 overstates `"on a pipeline call"` on fast path 1 for third-party transports. | **1 `nit:`** (Finding #2) |
| Paginator two-`@` origin-before-strip vs Redirect strip-before-origin (`SD-40`, `SD-41`, `SD-44`, `SD-59`, `PAGE-19`, `PAGE-23`, `PAGE-37`, `TRUST-9`, `§8.3`, `§10.5`, `§10.6`, Plan S8 P1) | Traced all 5 inputs (`https://u@x:S3CR3T@A/p2`, `https://é@A/p2`, `https://u:p@A/p2`, `https://u@x:S3CR3T@B/p2`, `https://B\@A/p2`) on Redirect, Paginator/pipeline, and Paginator/lambda `Sender` + probed `java.net.URI` / `URL` behavior in `UriProbe.java`. All consistent *except* `PAGE-37` (`spec-ledger.md:935`), which still asserts origin-less links are sent credential-free (Auth skips, secret check strips). | **1 `issue:`** (Finding #1) |
| `#292`, `#294`, `#325` in `§10.5` vs issue ledger | `§10.5` L4246 removed stale `"the issue ledger's rows with no proof"` parenthetical; matches `issue-ledger.md:327,329,331` (each now holds its probed `a204323` reproduction). | Pass |

### Cell 2 — Plan & Ledger consistency (script-verified)

| Check | Script / command output | Result |
|---|---|---|
| Issue ledger `§15` counts & `§16` `diff` (`B="$F"`) | 345 rows (123 `Closes`, 95 `Referenced`, 69 `Untouched`, 44 `Closed already`, 8 `Not planned`, 6 `Comment`; 6 confirmation-dependent); `diff` exit 0. | Pass |
| `§16` closing block length at `d31ad72` and HEAD | `6,206` chars (with trailing newline; `6,205` without) at both `d31ad72` and HEAD; byte-identical. | Pass |
| Plan `Goals ∪ §3.5` covers 100% of 137 `Closes`/`Comment`/`Not planned` issues | 137/137 covered, 0 missing, 0 extraneous in `§3.5`. Checked all 9 newly placed issues (`#222`, `#228`, `#237`, `#244`, `#246`, `#260`, `#262`, `#263`, `#268`) against S6/S7/S8 commits & exit rules: 8 exact matches; `#222` placed in `T1` in `§3.5` (L616) still appears in `J3` (L821). | **1 `nit:`** (Finding #3) |
| Spec ledger `§5` counts & Plan `§3.4` 406/406 placement | 458 verdict rows (`171 keep`, `168 amend`, `117 delete`, `2 move`), 119 new, Appendix C `664 - 117 + 119 = 666`, 27 contradictions. Escaped-pipe Python parser confirmed 406/406 actionable rows placed exactly once in `§3.4` and once in slice commits, matching per slice (S1: 2, S4: 68, S5: 28, S6: 134, S7: 19, S8: 37, S9: 117; total 406). Rule 2 floor holds: `SSE-31` in S8 (SD-83=S8, SD-105=S5), `TRANSPORT-38` in S5 (SD-29=S5, SD-59 exempted to S5 by Rule 2). | Pass |
| Plan S4 c14 bound-call plants vs Design `§10.9` row 8 | All 5 bound-call plants of `§10.9` row 8 (cascade, refused registration, region end, driver, parent-only walk) named in Plan S4 c14 (L741). | Pass |
| Plan `§7` & `§8` `interleavingTest` invocation counts | Zero stale `"200 invocations"` claims; `§7` L1059 and `§8` L1123 defer to `§2.4`; `§7` L1076-1077 states 200 each + 350 for two-level. | Pass |
| Plan `§2.3` `#555` & all 4 doc headers | `gh api 'repos/dexpace/java-sdk/issues?state=all&per_page=1' --jq '.[0].number'` → `554` (`#555` is one past). All 4 doc headers record `a204323` with no moving `origin/main` label. `git diff 00581ff HEAD -- issue-ledger` changes only header L3. | Pass |

### Cell 3 — Shipping, style, merge, and PR body checks (`b7aa946`)

| Check | Command / output | Result |
|---|---|---|
| `subjects.py` | `python3.14 .claude/skills/java-sdk-shipping-prs/scripts/subjects.py --base origin/main --pushed origin/claude/festive-volta-g6jd3q 553 "docs: add the pipeline plugins system design and build plan"` → exit 0, 2 findings on already-pushed commits (`eaee5f7` 73 chars, `89ee3e6` 74 chars), both disclosed in PR body. | Pass |
| Merge commit `b7aa946` | Parents `e8e8527` + `d83be59`; title `Merge branch 'main' into claude/festive-volta-g6jd3q`; `d83be59` (`#554`) touched only `.agents/environment.json` and `.agents/setup.sh`; `git diff d83be59...b7aa946 --name-only` contains only `docs/superpowers/` and `pr-553-evidence/`; `git diff d83be59..b7aa946 -- 'sdk-*/'` is empty (0 lines); `git diff --stat a204323..origin/main -- docs/product-spec.md` is empty. | Pass |
| PR #553 body & metadata | `OPEN`, `isDraft: true`, `labels: []`, `mergeable: MERGEABLE`, title 59 chars (66 with ` (#553)`). Every sentence verified against `b7aa946`. Open PRs: only `#553`. | Pass |
| Style, tables, leaks, `styleguide/` | Added non-table lines > 120 chars in `eb6fc0e..b7aa946`: 0 (the 2 pre-existing > 120 lines in `system-design.md:1554,1822` are unbreakable inline-code regex/path tokens). Broken markdown tables across all 4 docs: 0. Leak grep on 4 docs, commit messages `eb6fc0e..b7aa946`, and PR body: 0 hits. `styleguide` initialized cleanly at `d83f04a`. | Pass |
| CI run on `b7aa946` | `gh run list --commit b7aa94699c54f409b15a55327a6f447889c670ad --workflow ci.yml --event pull_request` → `completed` / `success` (run `50071499514`). | Pass |

### Angle Disposition Summary (all 12 angles)

- **correctness:** Clean on moved mechanisms (`Response.close()`, `canSend`, `SSE-31`, two-`@` resolution); 1 spec contradiction routed to `conformance`/`consistency`.
- **conformance:** **1 `issue:`** (`PAGE-37` at `spec-ledger.md:935` vs `§8.3`/`§10.5`). `TRANSPORT-38` and `SSE-31` verified against JDK 21 `checkURI`, `UriProbe.java`, and neighbour requirements (`TRANSPORT-33`, `SEAM-13`, `SSE-32`, `CALL-3`).
- **concurrency:** Clean (`SD-27` handle/hooks CAS & `SseStream.close()` / `Call.cancel` / `asTransport()` / fast-path races verified; `§10.9` row 8 bound-call plants verified).
- **robustness:** Clean (all 5 hostile/userinfo URL cases traced across Redirect and Paginator over pipeline and lambda `Sender`; `canSend` verified).
- **contract:** Clean (docs-only PR; `HttpTransport.canSend` and `SSE-31` API/SPI contracts consistent).
- **design:** Clean (`SD-27` rejected 168 B alternative, `M24`, `SD-6`, `§B.18` verified).
- **reuse:** Clean (no duplicate mechanisms introduced in `eb6fc0e..b7aa946`).
- **testing:** Clean (Plan S4 c14 covers all 5 bound-call plants of `§10.9` row 8; S5 c2/c3 cover all 4 `TRANSPORT-38` plants; `interleavingTest` counts consistent).
- **performance:** Clean (byte arithmetic across `SD-6`, `SD-27`, `M24`, `§B.18` exact).
- **developer-experience:** Clean (0 broken tables, 0 added prose lines > 120 chars, clear wording except the 2 nits below).
- **consistency:** **1 `issue:`** (Finding #1, `PAGE-37`) + **2 `nit:`** (Finding #2 `§8.3` L3876; Finding #3 Plan L616 vs L821 `#222`).
- **claims-and-process:** Clean on shipping, merge, PR body, CI, leak grep, `subjects.py`, `#555`, 345/137/406 ledger counts; Finding #2 and Finding #3 also touch sentence accuracy.

## Probe artifacts saved

- `probes/commits.txt`, `probes/diffstat.txt`, `probes/diff_r8_r10.patch`
- `probes/cell1_broad_grep.txt`, `probes/cell1_transport_code.txt`, `probes/UriProbe.java`, `probes/uri_probe_out.txt`, `probes/jdk_checkuri_javap.txt`
- `probes/cell2_full.txt`, `probes/cell2_exact_secs.txt`, `probes/cell2_cmds.txt`, `probes/cell2_plan_exact.txt`, `probes/cell2_s7_and_s4c14.txt`, `probes/cell2_specific_commits.txt`, `probes/cell2_222_check.txt`
- `probes/cell3_shipping.txt`, `probes/pr553_body.md`, `probes/cell3_style_tables.txt`, `probes/cell3_r9_diff_style.txt`, `probes/cell1_and_3_details.txt`, `probes/cell3_tracker_and_other_files.txt`, `probes/cell1_2_final_sweeps.txt`
