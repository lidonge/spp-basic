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
| e2a74783 | S2 (ngr/s2 702f24d8): scenario blocks as `ScenarioTx.run($sppPlanN, ...)` / `ScenarioStages.run`, 6 transaction strategies and straight/* deleted | -781 |
| dc4d53a8 | s3-predicates (97906044): generated query SQL + typed binders; epyc gate (heavy.sh) 20/0/3 on S2 + predicates | -100 |
| 77bd8f76 | s3-writes (be39d330): typed write methods per table, rule-driven write session deleted; conflicts with S2 resolved (footprint in ScenarioTx.writtenRows); epyc gate (heavy.sh) 20/0/3 | -180 |
| cb944530 | S6 (ngr/s6 e4917de4): TCC/remote/catalog runtime deleted from Community (231 appframe tests with it; GeneratedServiceCatalog readiness-report messages have no replacement); dist pin 082cc660 (ngr/s6-port); epyc gate 20/0/3 | -48,027 |
| abcb740d | S7 (ngr/s7 00d9e717): JDBC caching connection, failure facts and idempotency key without reflection; 2 tests restored; epyc gate 20/0/3 | +24 |
| 512180ca | LocalTx slice 1 (ngr/s8-localtx 5c5335e0): unused LocalGeneratedServiceRuntime members and 5 plan classes deleted (24 tests with them); epyc gate 20/0/3 | -1,223 |
| ef2f310e | LocalTx step 1a (979e0234): TableOps statements take the caller's Connection (no JdbcTransactionScope reads); epyc gate 20/0/3 | -16 |
| dcf82038 | LocalTx step b0 (614ed350): LocalTx is the one JDBC transaction, JdbcTransactionScope.execute delegates; epyc gate 20/0/3 | +45 |
| 0a88773a | LocalTx slice 1c (5eaa896a): writing atomics emit `$body(LocalTx $sppTx, ...)`, repositories bound to tx.connection(); epyc gate 20/0/3 | +75 |
| 54b31d8e | LocalTx step 2 (bf119f7c): writing updates register ArgumentRestore on their LocalTx, mark/rewind for failing blocks and savepoints, LocalTxRestoreTest (+4); epyc gate 20/0/3 | +124 |
| c2edbed5 | LocalTx step 3 (ede9cb41): plain LOCAL blocks emitted as `try (LocalTx)` + `callee.$body(tx, ...)` (petstore 14 blocks; 27 ScenarioTx.run left); epyc gate 20/0/3 | +49 |
| 72f37153 | LocalTx step c (64995e68): quantum LOCAL blocks on the LocalTx (ScenarioTx.quantum frame, QuantumCall.open(LocalTx)); hosted-push updates excluded; epyc gate 20/0/3 incl. opex-replay 14 | +166 |
| 35800876 | LocalTx d1–d3 (55573fd8): 12 files +282/-18, no .spp changes, no tests deleted (appframe 534, +5); epyc gate 20/0/3 incl. opex-replay 14 (13+1 recorded), qservice-push 32/0 | +82 |
| c8260a18 | LocalTx d4–d6 (96c9304e): LOCAL blocks with checks/branches, shared-data-source updates, ngr.ParallelGroup; 7 files +291/-78, no .spp changes, no tests deleted (appframe 536, +2); epyc gate 20/0/3 incl. opex-replay 14 (13+1 recorded) | +25 |
| 78c432d3 | spp-basic PR #7 perf/pg-demo-latency (2cdd2c97): fewer PostgreSQL round trips per LOCAL quantum txn; 8 files +231/-17, no .spp changes, +4 tests (PostgresRoundTripTest, 2 skip without PG); epyc gate 20/0/3 incl. opex-replay 14 | +130 |
| 56492bbf | LocalTx slice (a) (d6842342): LocalTx block frames move from ScenarioTx to ngr.LocalBlocks (+QuantumBoundaries); 9 files +436/-234, no .spp changes, no tests deleted; epyc gate 20/0/3 incl. opex-replay 14 | +201 |
| 609ba21d | LocalTx e-d1 (d93fa3d3): quantum store moves to ngr.QuantumStores; 19 files +195/-136, no .spp changes, no tests deleted; integration fix in the merge: PR #7 findCurrentValues now calls QuantumStores.pendingLocalQuantumValue (first gate failed to compile); epyc gate 20/0/3 incl. opex-replay 14 | +59 |
| 1ca3220b | LocalTx e-d2..e-d3 (b683c9c4): LOCAL block and quantum store tests run the emitted LocalTx shape (ngr/EmittedBlock); DefaultTransactionManagerTest (27) replaced by QuantumStoreTransferTest (12) + TransactionParticipantProxyTest (2), deletions mapped in 0e28681d/b631853b; appframe 540 -> 526 tests; no .spp changes; epyc gate 20/0/3 incl. opex-replay 14 | 0 |
| a5cda326 | LocalTx e-d4 (750e0c43): A-415 coverage for the deleted participant tests (+7 tests) and LocalTx.runRestores records UNKNOWN when a restore throws; no .spp changes; epyc gate 20/0/3 incl. opex-replay 14 | +2 |
| 1533665f | LocalTx P0 + b1 + c1 (9ac7091b): APP scope snapshot rules written by the generated $body (ScopeSnapshotWritesTest); AT/XA/QUANTUM and unplanned blocks on LocalTx (LocalTx.alongside); spptest atomic updates + scheduled services on LocalTx; 12 files +654/-77, no .spp changes, +4 tests, none deleted; epyc gate 20/0/3 incl. opex-replay 14 | +306 |
| c24bfc1f | LocalTx b2 (d37c0c07): generated LocalBlocks.parallel for prepared-update batching; staged mixed-mode blocks as generated LocalTx stages; REQUIRES_NEW/NESTED and nested independent blocks on LocalTx; 18 files +739/-53, no .spp changes, +13 tests, none deleted; epyc gate 20/0/3 incl. opex-replay 14 | +167 |
| d3903924 | LocalTx b2/b3/c2 (746d3624): hosted-push quantum updates, schedules and constraints on LocalTx; read-only, quantum-read and technical-bound blocks on LocalTx; hand-written single updates join an open block; 8 files +201/-39, no .spp changes, +3 tests, none deleted; epyc gate 20/0/3 incl. opex-replay 14 | +55 |
| 028d7f33 | LocalTx e-d6 (10d75306): engine tests ported to the b2 generated forms; +15 tests, -32 deleted, each with a named replacement in 10d75306; no .spp changes | +0 |
| 37020786 | test fix: SourceTransactionPropagationTest restores the quantum access adapter (leak made DeclaredTransactionGroupTest fail on the Mac after d6 changed test order) | 0 |
| 0edd54c5 | ngr/community-xa-multids (7beeb1b9, A-452): Community XA/AT block over more than one data source is an error; +9 tests, no .spp changes; epyc gate (d6 + fix + xa) 20/0/3 incl. opex-replay 14 | +16 |
| 97be86c2 | LocalTx b4 (22583c7d): QUANTUM-mode/NESTED quantum/checked-nested blocks on LocalTx, TCC fails clearly (Enterprise only), SAGA blocks as generated LocalTx stages; generated ScenarioTx emissions 0. Behaviour change: declared SAGA blocks without a transactions policy now fail with COMMITTED_STAGE_COMPENSATION_REQUIRED (UNKNOWN) instead of leaving earlier updates silently committed. Conflict: b4 deletes SourceTransactionPropagationTest (took the deletion; 37020786 fix goes with it). +11/-3 tests, removals ported to LocalBlocksStagedTest; no .spp changes; epyc gate 20/0/3 incl. opex-replay 14 | +41 |
| 62dd7338 | LocalTx A-453 + ngr-f (b75e72b9): committed local SAGA stages compensated automatically; TxEmit generic-engine fallbacks are generation errors (NGR_TRANSACTION_FORM_UNSUPPORTED); ScenarioStages deleted, ScenarioTx a behaviour-free shell for spp-distributed; snapshot-rule decoration deleted (SPP_SNAPSHOT_RULES_NEED_LOCALTX_BODY). 44 files +1176/-1918, +12/-10 tests (deletions mapped in 4b052563/31a79ee3); integration fix: XaMultiDataSourceTest dropped the deleted getTransactionPlanMembers() (first gate failed to compile); no .spp changes; epyc gate 20/0/3 incl. opex-replay 14; spp-examples PR #72 and #80 build green on it (petstore 41/0, bank-deposit 90/0) | -442 |
| bd29b9fe | NGR step e (ngr/s9-no-dtm c8f7b742): ScenarioTx shell, DefaultTransactionManager and SagaTransactionGroupManager deleted (PHY coordinator string kept). Gate pin change: epyc ~/sppj/ngr-gate-baseline/inputs-ngr.kv spp_distributed 082cc660 -> eb9ba635 (spp-distributed ngr/e-localblocks, fetched into ~/sppj/perf-report-handoff-dist; backup inputs-ngr.kv.bak-1213-ngre). No tests changed, no .spp changes; epyc gate 20/0/3 incl. opex-replay 14, qservice-push 32/0 at 890a0e22/eb9ba63. spp-examples #72/#80 needed QuantumStores.clearLastContext() in PetstoreTestSupport | -116 |
| e4341558 | NGR g (ngr/s10-no-proxy 1d1a2f53): runtime participant decoration deleted (TransactionParticipantProxy, PhysicalBackendTransactionParticipant, ChainedTransactionParticipant, SourceScenarioService); scenario.mustache no longer extends SourceScenarioService. 15 files +11/-578; -4 tests (tests of the deleted classes); no .spp changes; epyc gate 20/0/3 incl. opex-replay 14, qservice-push 32/0 at 890a0e22/eb9ba63; reflection hits 33 -> 31; spp-examples #72/#80 green | -293 |
| df26e476 | NGR h (ngr/s11-no-reflect 445f6b79): query proxy -> generated BoundQuery, runtime decorator chain -> generated sppWire, per-call Method.invoke -> generated GeneratedCall.$call, record interceptors -> Impl::new. 34 files +360/-487; -2 tests (GeneratedServiceSignaturesTest with its deleted class); no .spp changes; epyc gate 20/0/3 incl. opex-replay 14; reflection hits 31 -> 22; spp-examples #72/#80 green, #81 build + load smoke OK | -166 |
| 2e5697e1 | ngr/staged-mixed (8fa08c48): LOCAL/XA stages share one LocalTx; committed AT stages compensated by row images (LocalBlocks.staged, SagaStageImages, WriteImage, JdbcTransactionScope.resume). 10 files +549/-43; +12 tests, 1 replaced (pinned the old AT behaviour, now StagedMixedModeTest); no .spp changes; epyc gate 20/0/3 incl. opex-replay 14; spp-examples #72/#80 green, #81 build + load smoke OK | +140 |

Pending order (checklist in extension-points.md section 5): S2 LocalTx follow-up (then the (now deleted: LocalGeneratedServiceRuntime and GeneratedApplicationDeployment, ngr/remove-local-runtime) remnants: QueryBindingServiceProxy and the decorate chain deleted in ngr/s11-no-reflect, TransactionParticipantProxy in ngr/s10-no-proxy; META-INF/spp reads, S3-writes role remnants), then the spp-basic main merge (after the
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
spp/pro/src) and spp-distributed 082cc660 (ngr/s6-port: b1ae6d5 + the Basic classes Enterprise compiles against, moved with the same FQNs).
Baseline runs keep inputs.kv. The earlier workarounds (qservice-client test deletion, OpexV011HostedPushTest patch) are
gone; previous script saved as `~/sppj/ngr-gate.sh.v2`. Each gate run uses its own maven repos under `<outdir>/m2`
and `<outdir>/m2-qs` (deleted at exit; `NGR_GATE_KEEP_M2=1` keeps them), because concurrent runs sharing one repo
overwrote each other's appframe.


## In flight (integrator v4, 2026-12-12 night)

* Gates run only through `~/sppj/heavy.sh -- ~/sppj/ngr-gate.sh <checkout> /ssd/sppj/work/ngr-int/out-<name>` (log next to it);
  never bypass heavy.sh or raise its -n. Merge confirmations go ONLY to the lead, never to slice owners (messages wake finished agents).
  Launch gates on main2 with `/ssd/sppj/work/ngr-int/ngr-launch.sh <name>` (refuses if main2 is in use; the log gets a
  HEAVY_EXIT= line to wait on). Two epyc checkouts: `~/sppj/work/ngr-gate-main` and the worktree
  `/ssd/sppj/work/ngr-gate-main2`. Never move a checkout while a gate (running or queued) points at it; a queued heavy
  job builds whatever the checkout holds when its slot frees.
* Next: LocalTx step (b) and later (owner a4eff7bbfa0b9d8cf, via the lead; order in /ssd/sppj/work/ngr-localtx-RESUME.md on epyc), then removing the LocalGeneratedServiceRuntime remnants (done in ngr/remove-local-runtime; was 33 forbidden-pattern hits, 6 false
  positives); spp-basic main merge after the freeze.
