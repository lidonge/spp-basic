# NGR integrator handoff

State of `ngr/main` (lidonge/spp-basic) and how to move it. Updated 2026-12-12 by the core integrator.

## Merged so far (in order)

| SHA | What | appframe/src/main |
|---|---|---|
| 9a5583a5 | C0 move: 198 emitter methods SppService -> *Emit (generated code byte-identical, 6 demos, 8,271 files) | 0 |
| 5ce8c461 | S5 interception (ngr/s5 305e926e) | -128 |
| 634b1485 | S8 test facade + generated probes (ngr/s8 070a099a) | +96 |
| b4a32c60 | S3 stage 1 typed tables (ngr/s3 4d930a38) | -812 |
| 6ea6c080 | S7a + S7b + S6 (ngr/s6-on-s7 a234ce25) | -385 |
| 53d3f945 | SPP_APP_MIGRATION diagnostics located at the declaration (RepairCliTest regression from S7) | 0 |
| 41fee151 | ngr/s6-tests: two S6-deleted generator tests restored with Community fixtures | 0 |
| e471443e, c61a60b2, 2904cba8 | spring-parity scripts follow the S7b/S8 test shapes | 0 |
| c21bee14 | S4 roles/reflection (ngr/s4 01d6ea1c) | -1,287 |
| 4d74bc01, 548072c8 | S1 quantum straight-line (ngr/s1 8a0a9957) + QuantumFundingRuntimeTest (803420f7); epyc gate 20/0/3 | -934 |
| cc50fd0b, 3e6f8f2d | S4 follow-up (5c7b041f, RoleAttachBindingTest replaces the 19 binder tests) + S1 prefabs (2729c4ea); epyc gate 20/0/3 | -11 |
| 4ff83d76 | S3 stage 2 (ngr/s3 e0c9d469): emitted DDL/selects, 12 S3-1 tests restored in GeneratedRepositoryTablesTest | -415 |
| ed9c841d, d4c3c4b3 | S1 prefab tip (53e8de08 + revert ae3246ff): scalar-unset and two-collection duplicate tests only (prefab compilation came with 2729c4ea); server-side amount API kept for spp-distributed | 0 |
| ebbdaad2 | web-entry (ngr/web-entry 011d62c4): generated per-app main in the catalog, APP `web { extension ... }` typed hook; epyc gate 20/0/3 | +5 |
| b1cca1b8, f9aa4588 | s3-final (55adfb77: services hand in their tables, repo-tables.list and TableRegistry.load gone, snapshot privacy assertion) + s1-prefab 9e1d6855 (catalogs.txt always written); epyc gate 20/0/3, no workarounds | -8 |

Pending order (checklist in extension-points.md section 5): s3-predicates, s3-writes, S2, final S7 deletion together with S6's TCC/remote classes, then the spp-basic main merge (after the
release freeze).

## How a merge is done

1. Worktrees on the Mac: `~/sppj/work/ngr-core` (branch ngr/main, pushes), `~/sppj/work/ngr-merge` (detached, merge +
   gate), `~/sppj/work/ngr-base` (baseline builds). Private maven repos `~/sppj/work/m2-core`, `m2-base`
   (never ~/.m2). Build helper: `~/sppj/work/mvnb.sh <worktree> <m2dir> <log> <mvn args>`.
2. `git merge --no-ff origin/ngr/<slice>` in ngr-merge; resolve onto the C0 layout (slice edits to moved SppService
   methods go into the matching `*Emit` static, which takes `SppService self`).
3. Local gate: `mvnb.sh ngr-merge m2-base <log> clean install -Pbasic-example -fae -Dmaven.test.failure.ignore=true
   -pl '!sdk-tools/language-server'` (language-server needs epyc). Compare test counts per module; account for every
   removed test (deleted with its code / moved / replacement named).
4. Push: `git -C ngr-core fetch ../ngr-merge HEAD && git merge --ff-only FETCH_HEAD && git push origin ngr/main`.
5. Full gate on epyc: bundle `git bundle create ngr.bundle 77793081..ngr/main`, scp to `epyc:~/sppj/work/`, update
   `~/sppj/work/ngr-gate-main`, then `~/sppj/ngr-gate.sh ~/sppj/work/ngr-gate-main ~/sppj/ngr-gate-out/<name>`
   (about 16 min). Baseline (main merge-base 77793081) is in `~/sppj/ngr-gate-baseline/`.

## Downstream pins (A-414)

NGR gate runs read `~/sppj/ngr-gate-baseline/inputs-ngr.kv`: spp-credit-card main e36cf088 (PR #5 merged, cardadapters in
spp/pro/src) and spp-distributed b1ae6d5 (ngr-compat 090ef32 + web-entry 64b06f2 + S1 qservice-client test port; branch ngr/s1-qclient-tests).
Baseline runs keep inputs.kv. The earlier workarounds (qservice-client test deletion, OpexV011HostedPushTest patch) are
gone; previous script saved as `~/sppj/ngr-gate.sh.v2`. Each gate run uses its own maven repos under `<outdir>/m2`
and `<outdir>/m2-qs` (deleted at exit; `NGR_GATE_KEEP_M2=1` keeps them), because concurrent runs sharing one repo
overwrote each other's appframe.


## In flight (integrator v3, 2026-12-12 night)

* s3-predicates merge candidate `0a743499` (ngr/s3-predicates 97906044 on c9bb5933; one conflict in RepositoryTableGenerator,
  resolved by keeping `RepositoryQueries.generate` and dropping the removed repo-tables.list block). appframe/src/main
  78,975 lines (c9bb5933: 79,075, -100); reflection-pattern hits 181 in 56 files (unchanged). NOT pushed to ngr/main until the
  epyc gate passes. Bundle on epyc `/ssd/sppj/work/ngr1.bundle`, checkout `~/sppj/work/ngr-gate-main` at 0a743499, queued as
  `heavy.sh -- ngr-gate.sh ... /ssd/sppj/work/ngr-int/out-pred` (log `/ssd/sppj/work/ngr-int/gate-pred.log`); all 20 heavy slots were
  held by other jobs, so it was still waiting for a slot. Gate outputs go under /ssd (root disk rule 12-12).
* ngr/s3-writes and ngr/s2 (matching spp-distributed commit) not yet delivered (no s3-writes branch on origin; s2 head 75a07c39 is only a main merge).
* Final S7 deletion + S6 TCC/remote classes: no owner found in plan (no-generic-runtime-plan.md says S7 deletion is last, S6 TCC trim approved as compile-time diagnostics); needs lead assignment.
