# Hide the full attack path (inherited marking from a restricted asset) - brainstorm

> Branch: `issue/8555_hide_full_attack_path` - Follows #8555 block G ("Attack paths: removed from that PR, to
> be redone differently", see [issue-8555-chained-and-autonomous-clearance.md](issue-8555-chained-and-autonomous-clearance.md))
> Size target: L (see section 8)
>
> Legend: **Verified** = read in the code on this branch. **To verify** = deduced or not read yet, check before
> coding. **Decision** = taken, with the reason.

## 1. The idea

A RED asset discovers a value (a finding or an output). A later step uses that value on a GREEN asset. For a
GREEN reader, the whole branch from the RED asset onward is hidden in the attack path, **including the green
nodes**, because they only exist through RED data.

```
blue inputs -> C (RED) -> green -> blue -> B (RED) -> green      full path
                |_______________ hidden for a GREEN reader _____|
```

Two pieces: (1) a marking on the attack path rows, (2) the engine carrying a marking along the data flow
(marking on the chaining inputs and outputs).

**Scope of this PR: the attack path only.** The Findings tab, the `Finding` entity and the search index are out
of scope (section 7).

## 2. What the code does today

| Fact | Status |
|---|---|
| `attackpath_execution`, `attackpath_finding` have **no** `marking_ids`; the per-simulation queries in `AttackPathExecutionRepository` / `AttackPathFindingRepository` have **no join to `assets`**; nothing under `service/attackpath` references markings. A GREEN reader sees the whole attack path of RED assets | Verified |
| Rows are frozen snapshots, no foreign key to `assets` (plain id columns such as `attackpath_execution_source_asset_id`); the only cleanup is `deleteAllBySimulationId` (simulation reset / delete). Nothing under `service/asset` references attack path | Verified (asset deletion: grep not exhaustive) |
| A RED asset is written to the attack path only when the **launcher** is cleared for it (`getAgentsAndAgentlessAssetsByInject` filters by clearance; block E reads the launcher for that) | Verified |
| `executionDetail` starts with `findByIdAndSimulationId` and returns `null` (404) when the row is not visible. The collector alerts (jsonb), the remediation snapshot, `command`, `terminal_output` and the rebuilt injector command line are all reached **only after that lookup**. `AttackPathSecurityPlatformResolver.resolve(e.getId(), ...)` has a single call site, fed with the loaded row; the collector and remediation repositories are used only by the ingestion service, the graph service and this resolver | Verified |
| Finding nodes are read under an asset node by endpoint, often with only `EXISTS (... AttackPathExecutionFinding ...)`, **not** through the execution row | Verified (`AttackPathFindingRepository`) |
| `WorkflowStateEntry` = `entry_type`, `entry_key`, `entry_value`, correlation hash/type. No provenance, no marking. Inserts are `INSERT ... ON CONFLICT DO NOTHING` (`WorkflowStateEntryRepository.insertInputs`, `insertCorrelated`) | Verified |
| `syncState(outputData, typeMappings, workflowRun)` is called from `InjectExecutionStep.processOutputAndStateSync`; it appends one delta to the global state, then `propagateToLocalStates` appends the matching values to the local state of the dependent step templates. All values of one call come from one producing step | Verified |
| The inputs of a step come from `ConditionService.tryAddBatch`: `comboPairs` holds one `(key, value)` per dynamic mapper, i.e. exactly the consumed entries. DEFAULT mappers are authored values. The combo hash (`comboIdentity`) is value-only | Verified |
| **Filter conditions are a boolean gate**: a leaf is satisfied if ANY value of the local then global pool matches (`isFilterTreeSatisfied`). They select no entry, so the entries that triggered a step are not in `comboPairs`. A step with a filter and a DEFAULT or no mapper consumes nothing through mappers | Verified |
| `DEPEND_ON` conditions only check that another step template ended: ordering, no data | Verified |
| `ExecutionBatch(inputString, usedMappers, hash)`; `createReadyStepFromBatch` -> `ActionStep.ready(template, input, run)` only receives the `input` JSON. `bakeTargetIntoStepData` already moves `_target` from the input to `_chaining_target` in the step data | Verified |
| A chained step runs one inject per scoped asset (`expandTargetBatches`, block F) | Verified |
| Markings: a row is visible when **all** of its `marking_ids` are in the reader's expanded set; null or empty = unmarked = visible. The reader's set is the highest order per type, expanded downward | Verified (`Asset.markingIds` javadoc, task2 design, `MarkingDimension`) |
| **A table is markable when it has a column named exactly `marking_ids` of type `text[]`** (`MarkingFilteringConfig`, schema-driven). It is filtered only when listed in `openaev.marking.active-tables` (and the MARKING flag is on) | Verified |
| The prod default is `openaev-api/src/main/resources/application.properties:690`: `openaev.marking.active-tables=assets`; the dev profile sets the same value (`application-dev.properties:281`, a gitignored local file). The test resources pin `assets` too (`src/test/resources/application.properties:254`, several `@TestPropertySource`) | Verified |
| `MarkingDimension.writePredicate` = `readPredicate`: an update or delete under a restricted clearance only reaches visible rows | Verified |
| Every `TenantScopedTransaction.execute` / `executeNew` sets `app.current_markings` to the **system clearance** (every marking of the tenant). All attack-path writers use `tenantTx.executeNew(TxCtx.forTenant(...))`; `AttackPathFindingWriter` is raw JDBC, outside the inspector | Verified (`run()` calls `setMarkingScope(systemClearance(resolved))`) |
| The marking-definition delete scrub (`UPDATE t SET marking_ids = array_remove(...) WHERE COALESCE(marking_ids,'{}') @> ARRAY[?]`) and `isAssigned` loop over `AllTablesWithMarkingIds.tableNames()`, derived from the schema, unconditional: the new columns are covered with no code change. **Only `assets` has an index for that shape**: an expression GIN `idx_assets_marking_ids ON assets USING GIN ((COALESCE(marking_ids,'{}'::text[])))` (`V6_20260921120000000__Mark_assets`). A plain or partial GIN on `marking_ids` would not match the `COALESCE`. The new tables would be scanned in full | Verified |
| `expandTargetBatches` embeds a `_target` in the batch input: one `ASSET` target per scoped `Asset` entity (authored scope rules, `scopeService.getValidAssets`), and, for external injectors, one `MANUAL` target per raw IP. **The manual IPs include every IPv4/IPv6 discovered in the global pool of the run** (`ScopeService.getValidManualTargetsFromScopeAndGlobalState`, denylist only, the allowlist does not restrict them): a second data path from state to step, outside the mappers | Verified |

## 3. Decisions

| # | Decision | Why |
|---|---|---|
| H1 | **Snapshot semantics (option A).** The inherited marking is computed and stored when the step runs, and never recomputed | Same choice as the frozen scope photos in #8555. Recomputing needs a live check (Java post-filter breaks the paged graph reads) or a re-stamp with downstream re-propagation and an index on the asset id columns |
| H2 | **The inherited marking of a step is the union of marking ids**: markings of the entries it consumed + markings of the asset it targets (+ the filter contribution, H9). It only grows along the path | A union of ids is read as "the highest" by the subset rule: a reader must hold every id. Hop-by-hop is better than "highest marking of the first asset": on GREEN -> RED -> GREEN, the first-asset rule would leave the last stage visible |
| H3 | **`marking_ids text[]` on `attackpath_execution` and `attackpath_finding`**, and both tables added to `openaev.marking.active-tables`. The column must be named exactly `marking_ids` (not `attackpath_execution_marking_ids`): the schema detector matches the name | `attackpath_finding` cannot be skipped: its nodes are read without the execution row |
| H4 | **`marking_ids` on `workflow_state_entries`, but this table is NEVER listed in `active-tables`** (guard test: the shipped configuration does not contain it) | Entries are engine-only (no read endpoint). The column makes the table markable by the schema detector; listing it would make the engine's own reads drop entries, silently |
| H5 | **The step's inherited marking is baked into the step data from the `input` JSON**, like `_target` -> `_chaining_target`: a `_chaining_markings` key. `onRun` and the finding copy read it from the `Step` they already receive | No new column on `steps`, no change of the `ActionStep.ready` signature |
| H6 | **MARKING flag off: compute nothing, store nothing** | Same rule as D9 of #8555 |
| H7 | **No marking on the collector, remediation and `step_data` JSON** | They are reached only through the execution row (section 2) |
| H8 | **State entries merge their marking by union.** One marking array per `syncState` call, stamped on every entry of the global and local deltas. The inserts become `ON CONFLICT DO UPDATE SET marking_ids = <union> WHERE marking_ids IS DISTINCT FROM <union>`. Entries are never split per marking | `DO NOTHING` would keep the first marking: a value stored unmarked by a GREEN step and rediscovered by a RED step would stay unmarked (fail-open). The `WHERE` avoids write amplification (ADR-011: a sync cost must not depend on the state size). The combo hash is value-only, so a split would not execute more combos anyway |
| H9 | **Filter contribution: union of the markings of the pool entries (local + global) whose key is read by a filter leaf of the step.** `DEPEND_ON` and steps with no condition contribute nothing | A filter is a gate on "any value of this key": without it, "RED scan finds port 445 -> GREEN exploit with a DEFAULT mapper" stays visible. Over-restrictive on purpose (any RED value of that key taints every consumer of the key); fail-closed. A precise variant (only the matching entries) needs `isFilterTreeSatisfied` to return them: follow-up |
| H10 | **Plain union, no compaction** | The rule needs every id, and a higher reader already holds the lower ones. Compaction needs the marking order, i.e. a read in the engine, which breaks "pure function, no I/O". The array is bounded by the number of definitions of the tenant |
| H11 | **No backfill of rows written before the PR** | A backfill from the live asset contradicts H1 and cannot rebuild the inherited chain: partial, so falsely reassuring. Remedy to state in the PR: reset and relaunch the simulation, which re-stamps |
| H12 | **Target contribution.** An `ASSET` target inherits `asset.marking_ids`. A `MANUAL` IP target inherits the markings of the global-state entries (keys IPv4 / IPv6) holding that IP. IPs and domains that come from authored scope rules contribute nothing. Both are added next to `addTargetToInput` in `expandTargetBatches` (`_chaining_markings`, H5) | The global pool feeds manual targets outside the mappers: without this, "RED scan finds 10.0.0.5, then a GREEN injector runs against 10.0.0.5" stays visible. Same value-level union as H8, so one aggregate read of the global state for the IP keys, not one per IP |
| H13 | **`isAssigned` keeps counting the attack-path and state rows**: no exclusion. A marking definition used only by inherited snapshot rows cannot be deleted until those simulations are reset or deleted. Stated in the PR | The marking really is applied to those rows, and an exclusion would be a per-table exception in a schema-driven list |
| H14 | **Union on the finding upsert accepted**: a finding reached by a RED and a GREEN path is `{RED}`, and a GREEN reader loses it even though their own path found it. Stated in the PR | Fail-closed and simple. The permissive alternative (visible when at least one linked execution is visible) needs the finding to be read through its links, like `findings_assets`, which the finding nodes' queries do not do today |
| H15 | **No new index** on the three tables in this PR. A marking delete and `isAssigned` scan them sequentially. Revisit with `EXPLAIN` on realistic volumes (the `assets` expression GIN `idx_assets_marking_ids` is the pattern to copy, with `CREATE INDEX CONCURRENTLY` on a large table) | `workflow_state_entries` is the write-hot table of ADR-011: a GIN adds a maintenance cost to every state insert to speed up a rare admin action. The two attack-path tables are small snapshot tables |

Rejected: computing the inherited marking at read time from the graph's kill-chain matching (`applyKillChain`,
`applyEventDependencies`). It matches by type, uses an `isBefore` time check and "mirrors the front", and it
cannot tell "no producer" from "producer hidden". A visibility rule must not rest on a heuristic.

Rejected: a marking carried in `Pair` / `WorkflowStateEntries.Input.values`. `Pair` is in equality and in
`ChainingHashUtils.hashTuple`; the read side carries a side map instead (section 4).

## 4. Design

1. **Schema** (one migration, nullable columns, no default, no backfill): `marking_ids text[]` on
   `attackpath_execution`, `attackpath_finding`, `workflow_state_entries`. Rows written before this PR stay
   unmarked, so they stay visible (limit, section 6). `workflow_state_entries` is a large table (ADR-011): follow
   `migration.instructions.md` rule 5 (nullable add without default, `lock_timeout` and retry). Add `marking_ids` to the
   `active-tables` configuration for the two attack-path tables only.
2. **Pure function** `union(markingSets...)`: unit-tested, no I/O, null and empty = no marking.
3. **Engine**
   - **Write side**: `syncState(..., markings)` stamps the producing step's inherited marking on the global delta and
     on every local delta (`WorkflowStateStore.append` takes it; `insertInputs` / `insertCorrelated` merge by union, H8).
   - **Read side**: `WorkflowStateStore.load` and the raw projections (`RawWorkflowStateInput`,
     `RawWorkflowStateEntry`) also return `marking_ids`; `WorkflowStateEntries` keeps them in a side map keyed by
     `(key, value)`. `tryAddBatch` unions the markings of `comboPairs`; the filter contribution (H9) is a union over the
     entries `fetchFilterContext` already loads for the filter keys (no extra query, section 5); the target asset markings are added in
     `expandTargetBatches`, next to `addTargetToInput`: `asset.getMarkingIds()` for an ASSET target, and for a MANUAL
     target the markings of the global entries holding that IP (H12; `ScopeService` returns them with the manual
     targets, one aggregate read). The queue consumer must run at system clearance for the `Asset` entities to be
     readable (section 5).
   - The result travels in the `input` JSON (`_chaining_markings`) and is baked in the step data (H5).
4. **Writers**: `AttackPathExecutionIngestionService.onRun` stamps the step's inherited marking on its rows;
   `AttackPathFindingIngestionService.copy` and `copyOutputs` stamp it on the finding rows. `AttackPathFindingWriter.insertFindings`
   gains the column and a **union** in its conflict branch (never overwrite, and `NULL` never erases an existing marking).
5. **Read side**: listing the two tables in `active-tables` is enough; the inspector filters every query.
   `executionDetail` returns 404 for a hidden row, which closes every JSON piece of section 2.

## 5. To verify before coding

Done (see section 2): consumed entries, finding upsert, writers under a restricted scope, other readers,
marking definition delete (`isAssigned` and schema-driven scrub), the clearance of the engine paths, `getValidAssets`,
asset deletion.

- [x] **Filter contribution (H9)** (checked 2026-11-30): `ConditionService.fetchFilterContext` (line 1197) already loads the input values of the filter leaf keys (`collectFilterKeyNames`), from the local and the global pool: `loadLocalEntries(..., keys, false, false)` and `loadGlobalEntries(..., keys, false)`, two statements. H9 needs **no separate aggregate query**: once the projections carry `marking_ids`, the contribution is a union over the entries already loaded. Still to confirm in slice 5: where `fetchFilterContext` is called, and what `resolveConditionKeyNames` returns for non-data keys (`EXECUTION_TIME`, `STEP_TEMPLATE_ID`), which carry no marking.
- [x] **System clearance in the engine path**: `StepEventService.handleReadyStepEvent` runs in `tenantTx.execute`, and `QueueChainingJob` calls `setScopeOnCurrentTransaction`, which also sets the system marking scope (`setMarkingScope(systemClearance(...))`). So `getValidAssets` reads RED assets and their `marking_ids`. Only an evaluation started by an HTTP request (`WorkflowService`, `createReadySteps(step, run, null)`) runs at the caller's clearance: it can only drop RED asset targets (fail-closed), never mislabel, because `workflow_state_entries` is not filtered (H4). A dropped target has no committed hash, so a later evaluation readies it.
- [x] **`getValidAssets`**: authored scope only (`ALLOWLIST` rules by asset id and by asset group, minus the denylist). No discovered asset, so H12 needs nothing more for ASSET targets.
- [x] **The primary-key lookup is filtered** (`findByIdAndSimulationId`): by construction (same inspector, `writePredicate` = `readPredicate`), and tested in `ChainedRunInheritedMarkingTest` (empty for GREEN, present for RED).
- [x] **Activation** (checked 2026-11-30): the tests pin `assets` themselves, in `src/test/resources/application.properties:254` and in six `@TestPropertySource` classes (`AssetLinkMarkingIsolationTest`, `AssetMarkingIsolationTest`, `PinnedActiveTablesFixtures`, `NotificationMarkingClearanceTenantScopeTest`, `CapabilityDecisionTenantTest`, `InjectVisibleStatusTest`). Changing the prod default at `application.properties:690` (and the dev one at `application-dev.properties:281`) does not affect them. `MarkedTables.restrictTo` throws at startup when a listed table has no `marking_ids` column, so the migration and the config change must land together (slice 1). `PinnedActiveTablesFixtures` guards the tenant list, not the marking list. `openaev.tenant.active-tables` was retired by the rebase (#10015): the tenant inspector gates every tenant table, so the two new tables are tenant-gated from creation, and only `openaev.marking.active-tables` remains a per-table switch. `MarkingCoexistsWithTenantV1Test` changed in that rebase (17 lines) and was not re-read: read it before slice 1. The integration tests of this PR pin the three-table list themselves. Note for reviewers: `MarkingDerivedTables` filters derived tables live from the marked row ("nothing is copied"); this design deliberately differs (stored snapshot, H1) because the attack-path rows have no foreign key to `assets`.
- [x] **Scrub and `isAssigned` cost** (H15): they scan every new table in full. Keep the `COALESCE` shape (it is the one the `assets` expression GIN index serves); do not rewrite the queries.
- [x] **Asset deletion code**: nothing outside the attack-path services touches `attackpath_*` (only `StepEventService`, the ingestion, graph and seed services, and the model); no foreign key to `assets`.
- [x] **Seed services** (checked 2026-11-30): both write synthetic data, so unmarked rows are fine and no stamping is needed. `AttackPathSeedService` uses batched raw JDBC with explicit column lists (the new nullable column needs no change). `AttackPathCausalSeedService` writes through `executionRepository.save` and `AttackPathFindingWriter.insertFindings` (lines 177 and 322): it must be updated only to compile with the new `FindingRow` / `insertFindings` signature (pass no marking).
- [x] **Migration timestamp** (checked 2026-11-30 after the rebase and a `git fetch`): the latest on `origin/main`, and on this branch, is `V6_20261129080000000` (`Add_vulnerability_affected_products`); the rebase added no later one. The new migration must be later; re-check at PR time.

## 6. Events and known limits

| Event | Result |
|---|---|
| Asset deleted | The path stays hidden: the marking is on the row |
| Asset marking lowered (RED -> GREEN) | Stays hidden (fail-closed, may surprise) |
| Asset marking **raised** after the run | **Stays visible** (hostname, IP, history). Accepted by H1 |
| Reader's clearance / group changed, reader deleted | Immediate: the reader's set is computed per request |
| Recipient (PERSON row) deleted | The row stays with its frozen email label; persons carry no marking |
| Launcher deleted | Rows unaffected; later steps run with zero clearance (#8555 doc, fail-closed) |
| Rows written before this PR | Unmarked, so visible. Reset and relaunch the simulation to re-stamp |
| Same finding reached by a RED and a GREEN path | The row is `{RED}` (union): a GREEN reader loses a finding their own path also found. Fail-closed, accepted (H14) |
| A value stored unmarked is rediscovered by a RED step after a consumer already ran | The consumer keeps its marking (H1); only later steps inherit the wider marking |
| Marking definition used only by inherited snapshot rows | `isAssigned` is true: its deletion is refused until those simulations are reset or deleted (H13) |
| A step evaluation started by an HTTP request of a GREEN user | RED asset targets are not readied by that evaluation (fail-closed); a later evaluation, at system clearance, readies them |

Known limits, to state in the PR description (with a follow-up issue each):
- The inject on the green asset stays readable through the inject API and the Execution page (`inject_content`
  JSON, execution traces, expectations). "Action details" opens it.
- The Findings tab is not covered (out of scope). Checked in `FindingRecordingService` and `FindingCapableOutputProcessor` (2026-11-30): a finding is keyed by (type, value hash, location); the location is the `asset_id` of the injector output, i.e. the asset where it was detected, or the unknown location when the output names none. The `findings` table is already hidden per asset (`MarkingDerivedTables.FROM_ASSETS`: visible when it has no asset or at least one visible asset). So (1) a finding detected on a RED asset is already hidden from a GREEN reader; (2) a finding detected on a GREEN asset from a RED value stays visible; (3) a finding with an unknown location has no asset and is visible to everyone, whatever its origin. Cases 2 and 3 stay open after this PR (follow-up issue).
- `consumedFindingKeys` values come from the step template's conditions: authored, not discovered, so no inherited marking.
- The filter contribution is pool-wide per key (H9): over-restrictive, a precise variant is a follow-up.

## 7. Out of scope

- Findings tab, `Finding` entity, `findings_assets`, `FindingRecordingService`, finding dedup across paths. Note: `FindingRecordingService.linkLegacyLocation` is marked "temporary: removed in chunk 7, once the readers go through `finding_locations`", so `findings_assets` (cited in H14 and in `MarkingDerivedTables.FROM_ASSETS`) is expected to change; re-read it before relying on it.
- Search index and dashboards (S4).
- Live re-check or re-stamp when an asset's marking changes (options B and C, follow-up).
- Filter contribution limited to the entries that matched (H9 follow-up).
- A value produced by both a RED and a GREEN asset: the shared state entry is `{RED}` (H8 union) and hides the GREEN branch. Follow-up described in section 10.

## 8. Tests and slicing

Tests, in the style of `ChainedRunDispatchParityTest` (real DB, real GREEN and RED users). The end-to-end ones chain the
real engine components (target expansion, `syncState`, mapper batch, `ready`, `onRun`) and read the graph through a
request made under the reader's authentication. They live in `ChainedRunMarkingScenario` (shared fixtures),
`ChainedRunInheritedMarkingTest` (MARKING on, the three attack-path tables pinned on the activation list) and
`ChainedRunInheritedMarkingFlagOffTest`. Injectors, executors and the HTTP layer are not reproduced.

| Case | Expected | Test |
|---|---|---|
| RED C -> value -> GREEN asset, GREEN reader | No row from C onward in the graph feed; `executionDetail` = 404 | `ChainedRunInheritedMarkingTest` (the finding node under the GREEN asset is not asserted there) |
| Same, RED reader (control) | Everything | `ChainedRunInheritedMarkingTest` |
| Marking handed to each step, and stored on the state entry | `{RED}`, `{RED, GREEN}`, `{GREEN}`; the entry is `{RED}` | `ChainedRunInheritedMarkingTest` |
| GREEN -> RED -> GREEN | The last stage is hidden (H2) | `ChainedRunInheritedMarkingTest` |
| RED scan value gates a GREEN step through a **filter** | The GREEN step is hidden (H9). Uses a filter with no mapper; a DEFAULT mapper is not tested separately | `ChainedRunInheritedMarkingTest` |
| A RED scan discovers an IP, a step then targets it as a MANUAL target | The GREEN reader does not see that step (H12). The row is recorded by an agent-based inject on the GREEN asset: the marking is read from the step, not from the shape of the target | `ChainedRunInheritedMarkingTest` |
| Reset by a GREEN user | Rows that inherited a RED marking are removed (system clearance of the writers) | `ChainedRunInheritedMarkingTest` |
| `findByIdAndSimulationId` for a hidden row | Empty for GREEN, present for RED | `ChainedRunInheritedMarkingTest` |
| MARKING off | No marking on a step, a state entry or a row; a GREEN reader sees every row | `ChainedRunInheritedMarkingFlagOffTest` |
| Same finding reached by a RED and a GREEN path | The marking is the union after the upsert, and `NULL` never erases it | `AttackPathFindingWriterTest` (the writer only: the finding copy of an executed step is not run end to end) |
| Same value stored unmarked, then rediscovered by a RED step | The state entry marking becomes `{RED}` (H8) | `WorkflowStateEntryRepositoryTest` |
| `workflow_state_entries` in `active-tables` | Guard test fails | `MarkingActiveTablesGuardTest` (reads `src/main/resources/application.properties`; the dev profile file is gitignored) |
| Unit: union function | Order, empty, null, blank | `ChainingMarkingsTest` |
| Batch input carries the consumed marking, the filter marking, and keeps the combo hash | See H2, H9 | `ConditionServiceTest` |
| RED asset deleted, then GREEN reader | Still hidden | **Not written** (the row carries its marking, so it should hold; no test yet) |
Slices (each reviewable alone): (1) migration + columns + `active-tables` for the two attack-path tables + guard test;
(2) union function; (3) state store: merge by union, read side with the side map; (4) engine: `syncState` stamp,
`tryAddBatch` union, target markings (asset and manual IP, H12), `_chaining_markings` in the step data; (5) filter contribution (H9);
(6) writers stamp the inherited marking (including the finding upsert union); (7) the integration tests above;
(8) optional: expression GIN index on the attack-path tables, only if `EXPLAIN` shows the scrub needs it (H15).

**Size**: the schema, the writers and the read side are small. The engine part (side map on the read side, merge by
union on the state inserts, copy to local states, filter contribution) is the heavy one: L.

**Status (2026-11-30)**: slices 1 to 7 are implemented. Slice 8 (an index) is not: H15 stands.

## 9. Pre-task checks and scope (2026-11-30)

### Checks

- **#10005** `feat(findings): chunk 6 connect the finding process to the new management`: may touch the finding ingestion changed in slice 6.

### Files changed (implemented 2026-11-30)

| Area | Files |
|---|---|
| New | Migration `V6_20261130170000000__Add_marking_ids_to_attack_path_and_workflow_state_entries.java` (three nullable `text[]` columns; `lock_timeout` and retry, outside a transaction); `ChainingMarkings` (union, JSON helpers, the `_chaining_markings` key) |
| Model (`openaev-model`) | `WorkflowStateEntry`, `WorkflowStateEntries` (side map), `RawWorkflowStateInput`, `RawWorkflowStateEntry`, `WorkflowStateEntryRepository` (inserts merge by union, H8) and `AttackPathExecution` (`marking_ids`). The three entities (`AttackPathExecution`, `AttackPathFinding`, `WorkflowStateEntry`) implement `Marked`, which `MarkedEntitiesTest` requires of every entity mapped to a table with a `marking_ids` column. `AttackPathFinding` maps `marking_ids` only for that reason: it is never saved through JPA (no `new AttackPathFinding()` and no `save` under `service/attackpath`), the raw JDBC writer owns the column, and rows are read through projections |
| Engine (`openaev-api`) | `WorkflowStateStore` (append and load with markings), `WorkflowStateService` (`syncState` overload with the marking; the unmarked path calls the plain append as before), `InjectExecutionStep` (bakes `_chaining_markings` into the step data, asset and IP target markings gated on the MARKING feature, `processOutputAndStateSync` passes the marking), `ConditionService` (`tryAddBatch` union, `checkCondition` filter markings), `StepService` (runtime step-data fields). `ScopeService` is **not** changed: the IP markings are read in `expandTargetBatches` with `loadGlobalEntries` |
| Attack-path writers | `AttackPathExecutionIngestionService.onRun`, `AttackPathFindingIngestionService`, `AttackPathFindingWriter` (`FindingRow` gains `markingIds`; a 10-argument constructor keeps unmarked callers; union in the conflict branch). `AttackPathCausalSeedService` is **not** changed |
| Config | `application.properties` -> `assets,attackpath_execution,attackpath_finding`. `application-dev.properties` holds the same value locally but is gitignored (`openaev-api/.gitignore`), so it is not in the PR |
| Not done | `docs/` marking page or a follow-up doc issue (docs-reviewer rule) |
| Not touched | Frontend, `api-types.d.ts`, search index, `Finding` entity, Findings tab |
| Tests | `ChainingMarkingsTest`, `MarkingActiveTablesGuardTest`, `WorkflowStateEntryRepositoryTest`, `AttackPathFindingWriterTest`, `ConditionServiceTest` (new cases), `ChainedRunMarkingScenario`, `ChainedRunInheritedMarkingTest`, `ChainedRunInheritedMarkingFlagOffTest` |
### To settle before coding

1. Link the PR to #9975 (`Closes #9975`): still to do when the PR is opened.
2. Read the diffs of #10005 for overlap: **not done**. Slice 6 changes `AttackPathFindingIngestionService`, which that PR may touch.

## 10. TODO after this issue: a value produced by both a RED and a GREEN asset

Decided: this PR keeps H8 as written (union, entries never split). This section records what a follow-up issue
will need. Nothing here is built in this PR.

### The case

A RED asset and a GREEN asset both discover port 445. `workflow_state_entries` is keyed by value only (ADR-011,
`uq_wse_input`), so there is one entry. H8 stamps the union, so the entry is `{RED}` once the RED step has written
it. A step that consumes 445 inherits `{RED}` and is hidden from a GREEN reader, although the GREEN asset found the
same value. What we want: the RED path stays hidden, the GREEN path continues and a GREEN reader sees it.

### Why splitting the entries is not enough

The anti-replay hash of a consumed combination is value-only (`ConditionService.comboIdentity`, then
`ChainingHashUtils.hashCombo`). The step runs once per value, with whichever marking the entry had at the first
evaluation. The run is evaluated right after each event commits (`StepEventService.evaluateAfterCommit`), so if the
RED write comes first, the step has already run as `{RED}` and its hash blocks a second run for the GREEN branch.

### What the follow-up needs

| # | Piece | Detail |
|---|---|---|
| 1 | Entry marking | Either (A) one row per (value, marking): the marking joins `uq_wse_input` and `uq_wse_correlated`, which means new unique indexes built `CONCURRENTLY` on the whole table and the old ones dropped (ADR-023), inserts back to `DO NOTHING`, and a read side that keeps only the minimal markings per value; or (B) one row per value with the least restrictive marking, updated only when strictly less restrictive (`existing @> new AND existing <> new`, or new empty): no index change, a marking only decreases, so few updates. B is the cheaper start; A is needed only if one value must keep several incomparable markings (RED and AMBER, neither dominating), which is rare. Today's H8 union is replaced by either |
| 2 | Marking in the execution hash | Append the combo marking to `hashCombo` only when it is non-empty, so unmarked combinations keep today's hash (its format must never change). When a value's marking drops from `{RED}` to `{}`, the combination gets a new hash and the step runs again, marked `{}`: that run is the one the GREEN reader sees. The `{RED}` run stays hidden |
| 3 | Dominance on the read side | For one value keep only the minimal markings (`{}` dominates everything). `{}` plus `{RED}` gives one combination, `{}`: no second run when GREEN wrote first |
| 4 | Tests | RED then GREEN: two runs, the first hidden from GREEN, the second visible. GREEN then RED: one run, visible. Legacy unmarked hash unchanged. Incomparable markings (RED, AMBER) |

### Cost and risks to decide before building

- **Duplicate execution.** In the order RED then GREEN, the same step runs twice on the same targets: a duplicate
  inject with its traces and expectations. `expandTargetBatches` runs one inject per scoped asset, so the repeat is
  one run per target if the target is part of the hash (the `commitHashes` javadoc says "or per-target
  combinations"; not traced yet).
- **Cascade.** The repeat produces the same values with the lower marking, so downstream entries drop too and their
  consumers run again: the duplicate can propagate along the whole branch. Bound it, or accept it explicitly.
- **Database cost is small** for B (a few extra `DO UPDATE`). For A it is dominated by the index rebuild on the
  write-hot table. Nothing here is measured; the figures of ADR-011 are estimates too.
- **Alternative without a second run**: re-stamp the first run's rows to `{}`. It needs downstream re-propagation,
  already rejected for #8555 (options B and C of section 7).

### What to keep compatible in this PR

- `marking_ids` stays a nullable `text[]`, null or empty = unmarked.
- All marking reads and writes of the state go through `WorkflowStateStore` and one lookup (the `(key, value)` side
  map of section 4), so the follow-up replaces one implementation, not its callers.
- The hash format does not change in this PR.
- State the limit in the PR description and link the follow-up issue.