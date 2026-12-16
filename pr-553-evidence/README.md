# Evidence behind pull request #553 (temporary — removed before merge)

This folder keeps the working evidence behind the four documents pull request #553 adds:

- `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md`
- `docs/superpowers/specs/2026-12-16-pipeline-plugins-issue-ledger.md`
- `docs/superpowers/specs/2026-12-16-pipeline-plugins-spec-ledger.md`
- `docs/superpowers/plans/2026-12-16-pipeline-plugins-implementation-plan.md`

It is here only so that nothing is lost while the documents are reviewed. **It is deleted in a commit before #553
merges** (the pull request's Test plan carries that step), so `main` never holds it. It is raw working material, not
documentation: files name the temporary paths they were produced in, and many sit beside build scripts that point at
throwaway copies of the repository at `a204323` (not included here). Rebuild such a copy with
`git worktree add <dir> a204323` and adjust the paths to run a probe again.

## Layout

| Folder | What it holds |
|---|---|
| `research/` | The measurements and analyses the first draft of the design was written from: the sdk-core inventory, the modules and build probes, the requirement map of `docs/product-spec.md`, the redesign issues, the folded issues and tracker sweep, and the repository rules |
| `issues/` | Issue bodies read from the tracker on 2026-12-16 |
| `reviews/` | The brief every review used, each round's addendum, and one report per review angle and round (`design-r<N>-<angle>.md`, `plan-r<N>-<angle>.md`): its matrix, findings, evidence and fixes |
| `probes/` | The programs and outputs behind the design's measurements (its Appendix B), by angle and round |
| `kprobe/`, `r1tools/`, `r3/`, `ledger/`, `sd/` | Helper scripts and extracts used to build the inventory, the requirement map and the ledgers |

## Probes worth knowing

| Probe | Where | What it shows |
|---|---|---|
| Call-state model checker | `probes/concurrency-r4/CallModel.java`, extended in `probes/concurrency-robustness-r5/` (`CallModel.java`, `NestedCallModel.java`, `README.txt`) and `probes/concurrency-robustness-r6/` | An exhaustive interleaving explorer over the engine's per-call protocol as the design states it, with rows derived from the CALL, ASYNC and PIPE requirements and planted defects as control (design §10.9, §B.20) |
| Lincheck probes | `probes/concurrency-r4/lincheck-probe/`, `probes/testing-r5/`, `probes/testing-r6/` | Lincheck model checking over real classes, including the run under Kover's agent that misses a planted race (why the interleaving test has its own task) |
| URL corpus | `probes/security-r4/`, `probes/security-r5/`, `probes/security-r6/` | The differential corpus of hostile URL spellings checked against OkHttp's and `java.net.URI`'s parsers (design §10.5 `UrlCorpusTest`, M15) |
| Allocation probes | `probes/alloc/`, `probes/design-reuse-performance-r*/` | The JMH allocation measurements behind the per-call budget (design §6.2.3, M22, M23) and the gate's flags |
| Timeouts and aborts | `probes/timeouts/` | OkHttp's call timeout cutting body reads; JDK 11 vs 21 cancellation |
| `-jvm-default` | `probes/jvmdefault/`, `probes/jvmdefault-compat/` | The effect of `-jvm-default=no-compatibility` on the API dumps and on Java callers |
| API shapes | `probes/contract-api-r*/` | Every public signature block in the design compiled under the build's flags and called from Java 8 |
| Reproductions | `probes/testing-r*/`, `probes/correctness-conformance-r*/` | The issue reproductions run at `a204323` that the issue ledger's Proof column records |
