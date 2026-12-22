# Task 4 — Markings, grants and capabilities in dashboards: Implementation Plan

**Design doc**: [`tech-design-dashboard.md`](./tech-design-dashboard.md):
- Part 1: how RBAC works today (Option B: The editor follows the parent);
- Part 2: how grants work today;
- Part 3: how dashboards work today;
- Part 4: the approach, security resolved in SQL with the filtered ids passed to Elasticsearch.

**Depends on**: Task 2 (`MarkingClearanceCacheManager`), Task 3 / Task 4 (asset markings,
`is_marking_set_allowed`), the tenant filter of the engine (`tenantFilter(TxCtx)`, #8162).

**Status** (2026-12-21). Merged in `main` with PR #8430 (issue #10693), behind the `MARKING` flag: the
steps marked ✅ below are production code. The 🔴 and 🟡 steps are the follow-ups, one GitHub issue each.

**Done**
- Every dashboard read is filtered by capability, grant and marking, behind `MARKING` (steps 1–7f).
- The three engines (es8, es9, OpenSearch) apply the same reader scope (steps 8–9). A unit test
  checks they build the same query. The reader filter itself is written once, as a JSON tree each engine
  parses (step 10).
- The global search goes through the same scope. With `MARKING` off it keeps `main`'s grant rule
  (#10194), rebuilt as a scope; the engine-specific search code of #10194 is removed.
- Grants are read per tenant (`PermissionService.rightsIn`), as the rest of `main` does.

**Left** (🔴 open question, to PO or the owners of another work; 🟡 to do)

| Step | What | Note | Issue |
|---|---|---|---|
| ✅ 10 | Reuse code between the es8, es9 and OpenSearch services | Reader filter written once (`EngineReadFilter`) | [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed) |
| ✅ 11 | Simplify `EngineReadScope` / its resolver, reuse more of the stream visibility | Rights view once per tenant, named registry factories, two guard tests | [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed) |
| 🔴 12 | Test matrix: what is left to test | | [#10675](https://github.com/OpenAEV-Platform/openaev/issues/10675) |
| 🔴 13 | Assets carry the ids of simulations the reader cannot see | Question to PO: option (b)? | [#10684](https://github.com/OpenAEV-Platform/openaev/issues/10684) |
| 🔴 14 | Asset labels in breakdowns ("deleted") | Waiting for PO | [#10685](https://github.com/OpenAEV-Platform/openaev/issues/10685) |
| 🔴 15 | Deleting a simulation opens its observations to a scenario-only reader | Review finding of PR #8430 (blocking) | [#10686](https://github.com/OpenAEV-Platform/openaev/issues/10686) |
| 🔴 16 | Expectation scores per reader | A group score still counts hidden assets | [#10687](https://github.com/OpenAEV-Platform/openaev/issues/10687) |
| 🔴 17 | Execution status per reader | Stored status leaks through filters and breakdowns | [#10688](https://github.com/OpenAEV-Platform/openaev/issues/10688) |
| 🟡 18 | Chained runs: hide by lineage (ADR-026) | Only asset markings are applied today | [#10689](https://github.com/OpenAEV-Platform/openaev/issues/10689) |
| 🔴 19 | Follow the new findings model (#7848) | Steps 7a, 7c, 7e and 4 tests are out of date | [#10682](https://github.com/OpenAEV-Platform/openaev/issues/10682) |
| 🟡 Bugs 1–6 | Six related bugs, one issue each | Bugs 1–5 still in the code on `main` (2026-12-14); bug 6 found in the manual pass (2026-12-21) | none yet |
| 🟡 20 | ADR, user documentation, release note | After step 22 | [#10690](https://github.com/OpenAEV-Platform/openaev/issues/10690) |
| 🟡 21 | End-to-end checks (§3) and a Playwright spec | API tests done; 12 manual checks and the spec left | [#10675](https://github.com/OpenAEV-Platform/openaev/issues/10675) |
| 🟡 22 | Performance on a `main` dump, SLO | | [#10691](https://github.com/OpenAEV-Platform/openaev/issues/10691) |

---

## 1) Scope

The approach was first proven end to end on **one engine**, then ported to the three; it is now
merged (#8430).

**In scope**

- The three dimensions of Part 4:
  - **capability** per indexed type;
  - **grant** per scenario, simulation or atomic testing;
  - **marking** per asset.
- **One rule for every dashboard read** (§4.5). A dashboard attached to a scenario's or simulation's
  Statistics tab is filtered exactly like a custom dashboard. There is no context-dependent rule.
- Proved on **es8** first, then ported to es9 (now the default engine) and OpenSearch (steps 8–9).
- **Every API that reaches `EngineService`** (inventory below), so no engine read stays unfiltered.

**Endpoints in scope.** Each also exists without the tenant prefix (`/api/…`); paths below are the
tenant-prefixed form `/api/tenants/{tenantId}/…`.

| Endpoints | Controller | Engine call (via) |
|---|---|---|
| `POST dashboards/{count,average,series,entities,entities-runtime}/{widgetId}` | `DashboardApi` | `DashboardService` → `count` / `average` / `multiTermHistogram` / `multiDateHistogram` / `entities` |
| `POST dashboards/attack-paths/{widgetId}` | `DashboardApi` | `DashboardService` → `EsAttackPathService` → `entities` + `multiTermHistogram` |
| `GET dashboards/search/{search}` | `DashboardApi` | `DashboardService` → `search` |
| `POST dashboards/adhoc/{series,count,average,entities,entities-runtime}` | `DashboardApi` | `DashboardService` (ad-hoc: widget configuration sent by the client) |
| `POST tenant-settings/home-dashboard/{count,average,series,entities,entities-runtime,attack-paths}/{widgetId}` | `TenantSettingsApi` | `CustomDashboardTenantService` → `DashboardService` |
| `POST scenarios/{scenarioId}/dashboard/{count,average,series,entities,entities-runtime,attack-paths}/{widgetId}` | `ScenarioDashboardApi` | `CustomDashboardService` → `DashboardService` |
| `POST exercises/{simulationId}/dashboard/{count,average,series,entities,entities-runtime,attack-paths}/{widgetId}` | `ExerciseDashboardApi` | `CustomDashboardService` → `DashboardService` |
| `GET attack_patterns/coverage` | `AttackPatternCoverageApi` | `AttackPatternService.getGlobalCoverage` → `multiTermHistogram` |
| `POST snapshot/{attack,vulnerability}-observations/search` (dev feature `BULK_SNAPSHOT_EXPORT`) | `SnapshotObservationApi` | `SnapshotObservationService` → `searchCursorPaged` |


**Related, but not an engine read:** `GET custom-dashboards/{customDashboardId}` (and the home,
scenario and simulation `…/dashboard` GETs) return the dashboard **definition** from SQL: its widgets
and their configuration. The page then calls the endpoints above for the data. These GETs need no
engine filter.

A widget filter can hold ids chosen by the author, such as the id of a hidden asset. What the reader
gets from it:

- **The opaque id only.** The definition carries no name. The frontend resolves the label with
  `POST /api/assets/options` (`AssetService.getOptionsByIds` → `assetRepository.findAllById`), a SQL
  read of `assets`, the root table of the marking rewrite: a hidden id resolves to no option.
- **No data.** The data endpoints remove hidden ids from `eq` / `not_eq` filter values, and the
  reader filter is ANDed with the widget filter, so a widget filtered on a hidden asset returns
  nothing and cannot be used to probe it.
- **Not covered by marking:** text the author wrote in a widget or dashboard title (an asset name
  typed by hand). That holds for any resource and is not an engine matter.

Pinned by `AssetOptionsMarkingIsolationTest`: a reader cleared `TLP:GREEN` POSTs a GREEN and a RED
asset id to `/api/assets/options` and gets the GREEN option only. The test passes; it has not been
run with the marking turned off to see the RED id come back. Filters on other types (scenarios,
teams, tags) resolve through their own `/options` endpoints and are outside this question.

## 2) Delivery steps

#### ✅ Step 1 — Failing tests first

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

Engine integration tests, in the style of `EngineServiceIntegrationTest`

#### ✅ Step 2 — Registry: index → resource type, asset fields, grant keys

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

A static registry (`EngineSecurityRegistry`, next to `MarkingDerivedTables` in spirit) describing, for
each indexed type

#### ✅ Step 3 — The scope object and its resolver

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

- `EngineReadScope` (`openaev-model`)
- `EngineReadScopeResolver` (`openaev-api`), built from the current user and the request's `TxCtx`:
  - **capability**: for each index of the registry, `PermissionService` READ on its resource type;
  - **grant**: when the capability is missing and the type is grant-managed, the user's grants of
    the matching `Grant.GRANT_RESOURCE_TYPE` (`RawUserAuth.getUser_grants()` already carries it);
  - **marking**: the hidden asset ids, under the same clearance as the SQL rewrite.
- **No cache**: the scope is resolved on every call, in production too. Caching is a step 22 decision,
  driven by the measurements.

#### ✅ Step 4 — Filters in `buildQuery`

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

Next to `tenantFilter(ctx)`:

1. **capability**: one clause per readable type;
2. **grant**: per grant-managed index, `(base_entity = X AND grant-key ∈ allowed ids) OR …`;
3. **marking**: `must_not terms(<asset field of X>, hidden ids)`, per index.

#### 🔴 Step 5 — Buckets, labels and returned documents

**Issue:** [#10681](https://github.com/OpenAEV-Platform/openaev/issues/10681)

A **bucket** is one group of an Elasticsearch aggregation, i.e. one bar or slice of a chart. In a
"scenarios broken down by asset" widget there is one bucket per asset: its key is the asset id,
its count the number of documents; the label shown (the asset name) is resolved afterwards.

What `buildQuery` does not cover:

- **aggregations** on asset-id fields (`base_assets_side`, `base_asset_side`, `base_endpoint_side`…):
  `exclude: <hidden ids>` on the terms aggregation;
- **labels**: `resolveIdsRepresentative` goes through `buildQuery`, so hidden assets do not resolve;
- **returned documents**: hidden asset ids stripped from every `*_side` array of `entities` results.

**Known gap**: for a user without `ACCESS_ASSETS`, the asset names of a breakdown do not resolve and
the bars are labelled **"deleted"** (§4.5). Fixed in step 14, once PO picks Option 1 or 2.

**DoD**: a scenario targeting `ASSET_GREEN` and `ASSET_RED` shows only `ASSET_GREEN` in its "by
asset" breakdown and in its returned `base_assets_side`.

#### ✅ Step 6 — Plumbing the scope to every caller

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

`EngineService` read methods take an `EngineReadScope` instead of `RawUserAuth`. 

#### ✅ Step 7 — Everything behind the `MARKING` feature flag

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

#### ✅ Step 7a — Grants: a simulation is read through its own grant (2026-10-21)

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

**Use case.** Group `Analysts` (no `ACCESS_ASSESSMENT`) is granted on scenario `S1`.

1. `S1` runs every day: each new simulation gets a **copy** of `S1`'s grants, so `Analysts` can read
   them.
2. The admin removes `Analysts`' grant from `S1`. Simulations created **afterwards** are not granted
   to `Analysts`; the **earlier** ones keep their copied grant.
3. The admin also revokes `Analysts`' grant on one earlier simulation `X`.

| What `Analysts` sees | REST API | Dashboards before 7a | Dashboards after 7a |
|---|---|---|---|
| simulations created while `S1` was granted | ✅ (copied grant) | ✅ | ✅ |
| simulations created after the grant was removed | ❌ (no grant) | ❌ | ❌ |
| a simulation of `S1` created **before** `S1` was granted | ❌ | ✅ **leak** | ❌ |
| simulation `X`, its own grant revoked, `S1` still granted | ❌ | ✅ **leak** | ❌ |
| their injects, expectations, findings | same as their simulation | leaked with it | same as their simulation |

**Why it leaked.** Dashboards accepted a document if *any* of its grant fields matched, so a grant
on `S1` opened every simulation of `S1`. The REST API never does that: a simulation is read through
its own grant only, and a scenario grant reaches it only by being copied at creation.

**Fix.** A document is checked on the grant of its **parent resource**: its simulation, else its
scenario, else its atomic testing (registry keys in that order; es8 `grantedQuery` uses the first one
set on the document). With `MARKING` off, nothing changes.

**Tests.** `EngineReadScopeGrantIntegrationTest` (real grant rows): scenario grant only, simulation
grant, simulation grant revoked, atomic testing. `CursorPagedSearchTest`: a simulation grant reveals
its observation, a scenario grant alone does not. Matrix rows G2, G6, G8–G11 (step 21).

#### ✅ Step 7b — Filters on targeted assets: only visible assets count (2026-10-21)

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

**Use case.** Asset `RED` is `TLP:RED`, asset `GREEN` is `TLP:GREEN`. Scenario `S1` targets
`GREEN` and `RED`; scenario `S3` targets `RED` only. A `TLP:GREEN` reader opens a dashboard whose
widget counts "scenarios targeting `RED`" (built by an admin, or through a dashboard parameter).

| What the `TLP:GREEN` reader sees | REST API | Dashboards before 7b | Dashboards after 7b |
|---|---|---|---|
| `S1` in a list | ✅, targets: `GREEN` | ✅, targets: `GREEN` | ✅, targets: `GREEN` |
| scenarios targeting `RED` | none | **2** (reveals `RED` and who targets it) | none |
| scenarios with no target | `S3` (its only target is hidden) | not `S3` | `S3` |
| scenarios targeting `GREEN` | `S1` | `S1` | `S1` |

**Why it leaked.** The returned targets were already cleaned, but a widget's filter was evaluated on
the stored document, hidden targets included.

**Fix.** A filter on a target field only looks at the visible targets: hidden ids are removed from
`eq` / `not_eq` values (after dashboard parameters are resolved), and the other operators (`empty`,
`not_empty`, `contains`, ranges) run a small script that skips hidden ids. Readers with no hidden
asset get the same query as before.

**Tests.** `EngineReadScopeIntegrationTest`, group "Filters on dependency fields": 10 cases on
inject targets, the same field and rule as scenarios (`eq`, `not_eq`, `empty`, `not_empty`,
`contains` on part of an id, ranges, a parameter, an unrestricted reader); 7 of them fail without
the fix. Matrix rows M14–M16 (step 21).

####  🔴 Step 7c — Findings on several endpoints: one visible endpoint is enough

**Issue:** [#10682](https://github.com/OpenAEV-Platform/openaev/issues/10682), with step 19

**Use case.** Asset `RED` is `TLP:RED`, asset `GREEN` is `TLP:GREEN`. A scan produced finding `F1` on
`GREEN` and `RED`, finding `F2` on `RED` only, finding `F3` on no endpoint. A `TLP:GREEN` reader opens
the findings list and a "findings by endpoint" widget.

| What the `TLP:GREEN` reader sees | REST API | Dashboards before 7c | Dashboards after 7c |
|---|---|---|---|
| `F1` (GREEN + RED) | ✅, endpoint: `GREEN` | ❌ **missing** | ✅, endpoint: `GREEN` |
| `F2` (RED only) | ❌ | ❌ | ❌ |
| `F3` (no endpoint) | ✅ | ✅ | ✅ |
| findings count | 2 | 1 | 2 |
| "findings by endpoint" | `GREEN` only | `GREEN` only | `GREEN` only |

**Why it differed.** A finding's endpoints are one multi-valued field (`base_endpoint_side`), and
dashboards dropped the document as soon as **one** value was hidden. The REST API keeps a finding
with **one** visible asset (`MarkingDerivedTables.FROM_ASSETS`, `MarkingLinkedTablesRowsTest`).

**Fix.**
- Registry: `linkedAssetFields` next to `assetFields`, like link rows vs a parent link in
  `MarkingDerivedTables`. Findings declare `base_endpoint_side` there.
- es8: a document is excluded through a linked field only when it has values there and none is
  visible (option 1: the visible-references script of 7b, `exists` negated, only for readers with
  hidden assets).
- Returned findings: hidden endpoint ids stripped (`stripHiddenAssets`).
- If the script costs too much on a large findings index (step 22), option 2: an indexed endpoint
  count and a `terms_set` query, no security data in the index.

**Tests.** `EngineReadScopeResolverIntegrationTest`, group "Findings linked to several endpoints"
(real markings): `F1` listed with `GREEN` only, count 2, no `RED` bucket, both endpoints once `RED` is
granted, `F1` hidden once `GREEN` is re-marked `RED`. Matrix rows M6, M10 (step 21). Regression run
(engine, dashboards, findings, 551 tests): green, apart from `FindingRefeedEndToEndTest`, brought by
the `main` merge, which read the index with no scope; it now passes an unrestricted one.

####  🔴 Step 7d — Security platforms on a visible asset: a hidden platform is not shown

**Issue:** none yet

**Use case.** Asset `GREEN` is `TLP:GREEN`. Security platform `EDR-RED` is `TLP:RED` (a security
platform is an asset, so it can be marked), `EDR-X` is unmarked. Both report a detection on an
expectation of `GREEN`. A `TLP:GREEN` reader opens a dashboard with the expectations, an "expectations
by security platform" widget and a widget filtered on `EDR-RED`.

| What the `TLP:GREEN` reader sees | REST API | Dashboards before 7d | Dashboards after 7d |
|---|---|---|---|
| the expectation on `GREEN` | ✅ | ✅ | ✅ |
| its security platforms | `EDR-RED` not in the security platforms list | `EDR-X`, **`EDR-RED`** | `EDR-X` |
| "expectations by security platform" | — | `EDR-X`, **`EDR-RED`** | `EDR-X` |
| expectations reported by `EDR-RED` | — | **1** | none |
| an observation's platforms (reporting, succeeded) | — | with **`EDR-RED`** | without |

**Why it leaked.** Expectations and attack observations keep the ids of the platforms that reported
(`base_security_platforms_side`) and, for an observation, of those that succeeded
(`attack_observation_platforms_succeeded`). These fields were not in the asset reference fields, so a
hidden platform kept its bucket, matched filters and stayed in the returned documents.

**Fix.**
- Registry: both fields join `ASSET_REFERENCE_FIELDS`, so they get the bucket `exclude` and the 7b
  filter handling (visible values only).
- Returned expectations and observations: hidden platform ids stripped (`stripHiddenAssets`).
- The document itself is kept: it is about its asset (`base_asset_side`); the platforms are sources,
  like the targets of a scenario.

**Tests.** `EngineReadScopeResolverIntegrationTest`, group "Security platforms reporting on a visible
asset" (real markings): the expectation listed with `EDR-X` only, no `EDR-RED` bucket, a filter on
`EDR-RED` matches nothing, all back once `RED` is granted. `EngineReadScopeTest` (unit): both
observation fields stripped, nothing stripped for an unrestricted reader; 5 of them fail without the
fix. Matrix row M17 (step 21).

#### ✅ Step 7e — Observations whose run is not named: fail closed (review fix) (2026-10-23)

**Issue:** [#10683](https://github.com/OpenAEV-Platform/openaev/issues/10683) (closed)

**Use case.** Bob has the snapshot observation capability, no `ACCESS_ASSESSMENT`, and a grant on
simulation `S` only.
- Atomic testing `T` (not granted to Bob) finds `CVE-X` on asset `A`: the vulnerability observation
  `(A, CVE-X)` comes from `T`.
- Simulation `S2`, not linked to a scenario, is granted to Bob; its observation `(B, CVE-Y)` is
  exported, then `S2` is deleted.

| What Bob sees | REST API | Dashboards / export before 7e | after 7e |
|---|---|---|---|
| the observation of `T` | the findings of `T` need the `T` grant | ✅ **visible** | ❌ |
| the observation of `S2`, `S2` deleted | — | ✅ **visible, to every reader of observations** | ❌ |
| an admin, or a reader with `ACCESS_ASSESSMENT` | — | ✅ | ✅ |

**Why it leaked.** Grants are checked on the document's parent resource, read from its grant keys
(7a). A document with no key at all was read as "linked to nothing grantable", hence open. An
observation always comes from a run, but does not always name it: it keeps no atomic testing key, and
loses its simulation key when the simulation is deleted (the observation survives it). With `MARKING`
off, the export's `base_restrictions` filter kept the deleted-simulation case restricted.

**Fix.** Registry: `parentRequired` on the two observation types. es8 `grantedQuery`: for those types,
a document with no grant key matches no grant, so only the bypass reads it. The other grant-managed
types always carry a key (their own id, or their inject).

**Later, if product asks:** index the atomic testing (`base_inject_side`) on vulnerability observations,
with a re-feed, so an atomic testing grant opens them.

**Tests.** `CursorPagedSearchTest`, group "restrictions": a reader with no grant sees neither
observation; a simulation grant does not open the atomic testing observation, the admin reads it; once
its simulation is deleted (`bulkDelete`), the observation is closed to the reader granted on it and to
a reader with no grant, and stays readable by the admin. All three fail without the fix.

#### ✅ Step 7f — Quick fixes from the PR review (2026-10-23)

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

From the review of 2026-10-23 (code, security, multi-tenancy and performance reviewers).
- **A finding's `base_dependencies` holds its hidden endpoints.** A finding on `GREEN` + `RED` is
  returned with `RED` in `base_dependencies`. Strip hidden ids from `base_dependencies` for every type
  (not `@JsonIgnore`: cascade delete relies on it).
- **`eq` in `and` mode with a hidden value widens the match.** `eq [GREEN, RED]` (and) becomes "targets
  `GREEN`"; it must match nothing.
- **`hiddenAssetIds()` rebuilt per document** (Copilot's open comment): check `unrestricted` first,
  compute the union once.
- **Keep `ASSET_REFERENCE_FIELDS` and `stripHiddenAssets` in sync:** a reflection test (every field
  exists, every model holding one gets it stripped), so a 7d-like gap fails a test.

**Tests.** `EngineReadScopeTest` (findings group, dependencies, the guard), the `and`-mode case in
`EngineReadScopeIntegrationTest`, no hidden id in the returned JSON in
`EngineReadScopeResolverIntegrationTest`. Each fix reverted alone fails its own test; the guard
catches a strip case removed (`EsScenario`).

#### ✅ Step 8 — Port to es9 (dashboards and OpenGRC export) (2026-12-14)

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

`main` now detects the engine from the server, and Elasticsearch 9 is the default. es9 is regenerated
from es8, apart from the client API differences. The OpenGRC snapshot export applies the reader filter,
as es8 does; the former grant-only filter (`buildQueryRestrictions(scope.legacyGrantUser())`) is left
for the export with `MARKING` off only.

#### ✅ Step 9 — Port to OpenSearch (dashboards and OpenGRC export) (2026-12-14)

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

The es8 changes replayed on `os3/OpenSearchService`. `EngineReadScopeQueryParityTest` checks that the
three engines send the same query for the same scope.

#### ✅ Step 10 — Reuse the reader filter across es8, es9 and OpenSearch (2026-12-16, to review)

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

**Problem.** The reader filter (`readerFilter`, `tenantClause`, `rulesQuery`, `grantedQuery`,
`onlyHiddenAssets`) and the filter on visible references (`visibleReferencesQuery`, its Painless script)
were written three times, one per engine. Only `EngineReadScopeQueryParityTest` kept them in sync.

**Done.** `EngineReadFilter` (`openaev-model`, `engine/security`) builds these clauses once as a plain JSON
query tree, with no client type. Each engine parses it with its own client: es8 and es9 with
`Query.withJson`, OpenSearch with `Query._DESERIALIZER` (its builder has no `withJson`). The three
services lose about 810 lines. `queryFromBaseFilter` keeps only its early return to
`EngineReadFilter.visibleReferences`.

**Checked.** For the same scope, the old and the new code build the same reader filter on the three
engines (compared as parsed trees: the old typed builder sent empty `must_not: []`, the tree leaves
empty clauses out, which changes nothing). `EngineReadScopeQueryParityTest` is unchanged and green, and
`EngineReadFilterTest` covers the visible-references rules.

**Left as is.** The `exclude` on hidden ids in the terms aggregations stays in each engine (one typed
call). The operator switch of `queryFromBaseFilter` is not touched: it exists on `main`, and the
visible-references switch is still a second copy of it (a single switch with a `visibleOnly` set would
remove it, at the price of changing code `main` already has in the three engines).

#### ✅ Step 11 — Simplify `EngineReadScope` / its resolver, and what to reuse of the stream (2026-12-16, to review)

**Issue:** [#10693](https://github.com/OpenAEV-Platform/openaev/issues/10693) (closed)

**Problem.** `EngineReadScopeResolver`, `EngineReadScope` and `EngineSecurityRegistry` were reviewed for
simplification, and for what they could reuse of `StreamVisibility`.

**Done.**
- **Resolver: one rights view per tenant.** `rulesIn` called `hasCapabilityPermissionInTenant` for every
  registry entry (about 30 times per tenant), and each call copied the `User` and set a field by reflection
  (`rightsIn`). The view is now taken once per tenant and used for every capability check and for the
  grants. Same answers, since the old call was `hasCapabilityPermission(rightsIn(...))`. A dashboard page
  resolves the scope once per widget, so this cuts hundreds of user copies per page load (to measure in
  step 22).
- **Registry: named factories.** `EntitySecurity` had two positional constructors
  (`new EntitySecurity(a, b, c, List.of(), List.of("x"))`). They are replaced by `open`, `grantManaged`,
  `linkedToAssetsThrough` and `requiringParent`. Same content.
- **Registry vs SQL derivation test** (`EngineSecurityRegistryTest`). Every table of
  `MarkingDerivedTables` must be classified as indexed (`injects_expectations`, `findings`) or not. A new
  derived table fails the test until someone decides, and an indexed one must be hidden with its asset in
  the registry. It guards a drift that already exists: the registry says a finding can sit on several
  endpoints, while the SQL hides it with its one location's asset (step 18).
- **Several markings on one asset** (`EngineReadScopeResolverIntegrationTest`). An asset marked GREEN and
  RED stays hidden for a GREEN reader until the reader holds both, through the real `HIDDEN_ASSETS_SQL`.

**What the stream shares and what it does not.** `StreamVisibility` decides per event, in Java, from the
markings of the rows an event points to. The engine only receives sets of ids per reader, so the code is
not reusable. What is shared already: the clearance (`MarkingScopeSupplier`). What is left:
- The marking rule exists three times: the SQL function `is_marking_set_allowed` (clearance read from a
  database setting), `MarkingCtx.allows` (Java) and `HIDDEN_ASSETS_SQL` (clearance as a parameter, raw JDBC
  because the statement inspector would hide the rows it looks for). The new integration case pins the
  last one.
- The stream derives its rules from `MarkingDerivedTables` and the JPA mapping; the engine registry is
  written by hand. Deriving it would remove the drift for good but is bigger than this PR: the test above
  is the cheaper guard.
- The visible execution status (`InjectStatusUtils.visibleStatus`) is the part to reuse, in step 17.

**Left as is.**
- `EngineReadScope.stripHiddenAssets` (about 70 lines, six `Es*` models) could move to its own class so the
  record is pure data. It changes 20 call sites in the three engines and the tests: only if the review asks.
- `legacyGrantUser`, `resolveForSearch` and the `TenantRules` constructors serve the `MARKING`-off search
  of `main` (#10194) and documents with no tenant: they go with the flag.

#### 🔴 Step 12 — TODO a test matrix: what is left to tests

**Issue:** [#10675](https://github.com/OpenAEV-Platform/openaev/issues/10675), with step 21
#### 🔴 Step 13 — Assets carry the ids of simulations the reader cannot see

**Issue:** [#10684](https://github.com/OpenAEV-Platform/openaev/issues/10684)

**Problem.** An indexed asset (`EsAsset`) carries the ids of the simulations, scenarios and findings
it was involved in (`base_simulation_side`, `base_scenario_side`, `base_findings_side`), and widgets
can filter and group on them. The reader scope filters documents, not the ids inside a readable
document.

**Use case.** Bob has `ACCESS_ASSETS`, no `ACCESS_ASSESSMENT`, and a grant on simulation `S1` only. He
builds a widget "assets grouped by simulation": he gets a bar for `S1`, and also bars keyed by the ids
of `S2` and `S3`, which he cannot open. He learns they exist and which assets they targeted.

**How to reproduce** (test matrix G9, fixture `dashboard-matrix-manual`). The "asset list" widget does
not show these fields: read them in the API response.
1. Log in as `e2e-dash-green-granted@openaev.io` (then `e2e-dash-red-granted@openaev.io` for the
   second column).
2. DevTools, **Network** tab, filter on `entities`.
3. Open the matrix dashboard (`/dashboards/901612e8-238b-4fed-966b-b1232e8cf892`).
4. Pick the `entities/<widget id>` call whose response lists the assets (`dash-green-manual`,
   `dash-none-manual`, and `dash-red-manual` for `red-granted`).
5. For each asset in `es_datas`, read `base_simulation_side`, `base_scenario_side` and
   `base_findings_side`.

Ids of the fixture (simulations and scenarios share their names, tell them apart by id):

| Id | Name | Matrix |
|---|---|---|
| `5a23d90e…` | simulation "Dash S1 manual" | `SIM1` |
| `547c8753…` | simulation "Dash S2 manual" | `SIM2` |
| `961e8a25…` | simulation "Dash S3 manual" | `SIM3` |
| `69ebe8fd…` | scenario "Dash S1 manual" | `S1` |
| `423a6431…` | scenario "Dash S2 manual" | `S2` |
| `4d5c44c8…` | scenario "Dash S3 manual" | `S3` |

Expected for each asset: simulations `SIM1` only; scenarios `S1`, `S2` at most, never `S3`; findings
only those of the reader's finding list (G5: 2 for `green-granted`, 3 for `red-granted`; compare with
the `entities` response of the finding list widget).

Seen today (measured 2026-12-21): `dash-green-manual` carries `SIM1`, `SIM2`, `SIM3`, `S3` and 3 finding
ids; `dash-none-manual` carries `SIM2`. The reader gets the ids of simulations and a scenario they
cannot open.

**Who is affected.** Only a reader whose assessments are grant-filtered (no `ACCESS_ASSESSMENT`:
`green-granted`, `red-granted`), or who has no `ACCESS_FINDINGS` (for `base_findings_side`). A reader
with the capabilities can open every simulation, scenario and finding: markings hide assets only, and
a finding carried by a visible asset has a visible endpoint, so it stays readable. Only `EsAsset`
leaks: the other types carrying these fields (inject, expectation, finding, vulnerable endpoint,
observation) hold one simulation and one scenario, and the grant filter already drops a document whose
simulation is not granted.

**What leaks, three ways** (each needs its own fix):
1. **Returned documents**: list widgets return the asset with all its ids (what G9 measures).
2. **Buckets**: "assets grouped by simulation" has one bar per id, readable or not.
3. **Filters**: "assets where simulation = X" answers yes or no for an X the reader cannot open.

**Options**:
- **(a) Keep only the readable ids**, the same mechanism as hidden assets, reversed: hidden assets are a
  deny list (`hiddenAssetIds`), here it is an allow list (granted ids).
  - Documents: `EngineReadScope.strip` gets an `EsAsset` case keeping only the granted simulation and
    scenario ids (shared by the three engines).
  - Buckets: `include` the granted ids on the terms aggregation, next to the `exclude` of hidden assets
    (`ElasticService` es8, es9, `OpenSearchService`).
  - Filters: `EngineReadFilter.visibleReferences` and `VISIBLE_REFERENCES_SCRIPT` take an allow set as
    well as a hidden set.
  - Granted simulation and scenario ids are already in the scope (`grantFilters`). Readable finding ids
    are not: they follow the finding's simulation grant, so they need a query per read, unbounded on a
    large tenant. Cheaper: drop `base_findings_side` for these readers, as in (b).
  - Granted readers keep "assets by simulation" for their own simulations.
- **(b) Hide the fields from restricted readers.**
  - Documents: `strip` empties the three fields of an `EsAsset` for these readers.
  - Buckets and filters: a widget on assets that groups or filters on these fields is refused (an
    error shown in the widget). The check needs the widget's entity: the same field names on injects
    or expectations are legitimate and must keep working ("injects of `SIM1`" for `green-granted`).
  - Granted readers lose "assets by simulation" entirely, even for their own simulations.

| | (a) Keep only the readable ids | (b) Hide the fields |
|---|---|---|
| Returned documents (G9) | granted ids only | fields emptied |
| "Assets by simulation" for `green-granted` | bar for `SIM1` | refused |
| Findings ids | dropped (or a per-read query: larger) | dropped |
| Shared code | allow set in the scope, `strip`, `visibleReferences` and its script | `strip`, one refusal check |
| Per engine (×3) | `include` on the terms aggregation, allow set passed to filters | entity check before the aggregation and the filter |
| Tests | the three engines on documents, buckets, filters; `green-granted` sees `SIM1` only | documents and refusal on three engines; injects by simulation still work |
| **Size** | **M: about 1 week** | **S: about 2 to 3 days** |
| Risk | medium: a second, reversed id filter in every engine path | low; product cost: a widget refused for granted readers |

**Cheaper: (b)**, about half the cost of (a). The documents fix (emptying or filtering in `strip`) is
the same in both, a few hours, and alone closes G9; (a) and (b) differ on buckets and filters only.
Possible order: ship the documents fix first, then (b), and move to (a) only if granted readers need
asset breakdowns by simulation.

> ❓ **QUESTION** ❓ to PO: is option (b) ok, knowing a granted reader can then no longer group or
> filter assets by simulation, even on their own?

#### 🔴 Step 14 — Asset labels in breakdowns

**Issue:** [#10685](https://github.com/OpenAEV-Platform/openaev/issues/10685)

**Problem.** A Manager without `ACCESS_ASSETS` but with `ACCESS_ASSESSMENT` opens "scenarios broken
down by target asset". Each bar is the id of an asset within their clearance, taken from the
scenarios' `base_assets_side`; assets above it are already hidden (step 5). The REST API shows this
user those targets on the scenario (Option B, "the editor follows the parent"), so the bars are
legitimate.

The bar labels (asset names) are resolved afterwards by `resolveIdsRepresentative`, which reads the
asset index through the same reader filter. The reader may not read the asset type, so no name comes
back, and every bar is labelled "deleted". Misleading: the assets exist, and the user sees them on the
scenario.

**Seen on screen** (2026-12-21, test matrix R3, `green-no-assets` on "scenario by asset"): worse than
wrong labels. The API sends two buckets, `dash-green-manual` 3 and `dash-none-manual` 2, both labelled
"deleted"; the chart groups bars by label, so the two assets land on a single "deleted" position and
the reader cannot tell there are two. Any number of assets collapses the same way.

This weighs on the options: whatever replaces "deleted" must differ from one bar to the next, or the
bars still merge. Option 1 does (real names); option 2 needs a numbered label.

**Options** (design §4.5):
- **Option 1**: resolve the labels without the `ASSET` capability check, keeping the tenant filter and
  the hidden assets (markings). The user sees the real names, as on the scenario page.
- **Option 2**: keep the capability check, and give those bars a distinct label per asset ("restricted
  asset 1", "restricted asset 2"…) instead of "deleted"; "deleted" stays for assets really deleted. A
  single "restricted" label would merge the bars into one, as "deleted" does today (see above). The
  user still does not learn the names, but sees how many assets there are and each one's count.

**Option 1 against option 2.** Today the histogram resolves the bar names with
`resolveIdsRepresentative`, through the same reader filter as the data (`buildQuery(ctx, scope, ...)`);
without `ACCESS_ASSETS` no asset comes back, and a bar without a name falls back to `"deleted"`
(`ElasticService`, es8, es9 and OpenSearch alike).

| | Option 1: real names | Option 2: numbered "restricted asset N" |
|---|---|---|
| Backend lookup | resolve the names with a scope that drops the `ASSET` capability check and keeps the tenant filter and the markings (a RED asset is never named): one method per engine (×3), plus a way to derive that scope from `EngineReadScope` | must tell "not readable" from "really deleted": the same lookup without the capability check as option 1, used to test existence only |
| API | no change: the label becomes the name | a `restricted` flag per bucket: `EsSeriesData`, `api-types.d.ts` regenerated |
| Front end | none | number the restricted bars with `t('Restricted asset {n}')` in every chart showing a `*_side` breakdown (vertical and horizontal bars, donut, line); one English key, DeepL for the other eight languages |
| Other caller (domains, security coverage) | fixed with the same method | its own handling |
| Merged bars (seen above) | fixed: names differ | fixed by the numbering |
| Same as the REST API (Option B, "the editor follows the parent") | yes: the scenario page already shows these names | no: names hidden on the dashboard only |
| Names exposed | to a reader without `ACCESS_ASSETS`, for the ids already in its visible bars only | none |
| Tests | the three engines build the same query; one integration test: `green-no-assets` gets the names, never a RED one | the same, plus the flag, the front-end numbering and the translations |
| Security review | yes: names readable without `ACCESS_ASSETS` | lighter |
| **Size** | **S: about 2 to 3 days** | **M: about 1 to 1.5 weeks** |
| Risk | low: one method, three engines | medium: API change, every chart type, i18n |

**Recommended**: option 1. Consistent with the REST API, it fixes both the wrong label and the merged
bars, and it is the smallest change. Option 2 is worth its cost only if the PO wants asset names hidden
from readers without `ACCESS_ASSETS`, which the REST API does not do today.

> ❓ **QUESTION** ❓ to PO: is option 1 ok?

#### 🔴 Step 15 — Deleting a simulation opens its observations to a scenario-only reader

**Issue:** [#10686](https://github.com/OpenAEV-Platform/openaev/issues/10686)

**Problem.** Review finding of PR #8430 (blocking), confirmed in the code. An attack or vulnerability
observation carries `base_simulation_side` (its latest replay) and `base_scenario_side`. The simulation
is deliberately not in `base_dependencies`, so deleting it keeps the observation. But the delete runs
`SIDE_CLEANUP_SCRIPT` (es8, es9, OpenSearch), which removes the deleted id from every `base_*_side`
field: the simulation key disappears, the scenario key stays. `grantedQuery` then reads the scenario
as the most specific owner, and a scenario grant matches. `parentRequired` (step 7e) does not help: it
only closes documents with no key at all.

**Use case.** Bob has `ACCESS_DASHBOARDS`, a grant on scenario `S1` and none on its simulation `X`.
Observation `O` of `X` is closed to him (7a: a scenario grant never opens a simulation). An admin deletes
`X`: `O` is now open to Bob. Until the next indexing pass picks another replay, if there is one.

**Options** (to decide):
1. **Preserve the ownership.** The cleanup must not erase the simulation id of these types: keep it in a
   field the grant filter checks (a tombstone such as `base_deleted_simulation_side`), so a deleted
   simulation still closes the document to scenario grants. Needs a mapping change and a re-feed.
2. **Fail closed.** For `parentRequired` types, a document whose simulation key is gone matches no
   grant, only the bypass reads it. Simple, but it also hides the observation from a reader legitimately
   granted on the scenario. Safe only if no observation has a scenario key without ever having had a
   simulation: the SQL requires a replay, so it holds for the two observation types.

**To check first.** The same cleanup removes the simulation key from every `ASSESSMENT_KEYS` type
(injects, expectations, findings, vulnerable endpoints). Which of them can outlive their simulation, and
so show the same widening? Findings overlap with step 19.

**Tests.** Today none covers the deletion for a scenario-only reader (`CursorPagedSearchTest`, group
"restrictions", has the simulation-granted and no-grant readers only). Add: scenario-linked simulation, a
reader with a scenario grant only; observation hidden before the delete and still hidden after
(`bulkDelete`); the admin still reads it. It must fail without the fix.

**DoD**: no reader sees after a deletion what they could not see before it; the es8, es9 and OpenSearch
cleanups behave the same (`EngineReadScopeQueryParityTest` or a twin test).

#### 🔴 Principle for steps 16 and 17: the same value as the REST API and the UI

With `MARKING` on, every dashboard number is per reader: a count or a list covers what the reader can
see, as the REST lists do. That is the model, and such a number means "what you can see".

Steps 16 and 17 are another kind of value: a summary computed earlier over every asset and stored on
the document (a group score, an execution status). Shown as stored, it carries the hidden data: a
`TLP:GREEN` reader sees "failed" without any failed asset they can see. That is a leak, not a partial
number.

The product already recomputes these values from what the reader may see: the execution status
(ADR-024, `InjectVisibleStatusService`), the group verdict (#10382). And a hidden asset is absent, with
no placeholder (ADR-016, ADR-025). Hence the rule:

> **A dashboard shows the reader the same value the REST API and the UI show them. A value it cannot
> recompute that way is absent: never the stored one, never a third rule of its own.**

Otherwise the same person reads "Partial" on the inject page and "Failed" on the dashboard.

> ❓ **QUESTION** ❓ to PO: dashboards show what the viewer is cleared to see, so a KPI (e.g. the
> prevention rate of the quarter) differs from one viewer to another. Do we only state it in the
> documentation and the release note, and advise to produce official reports with a viewer cleared for
> everything? An on-screen "some data hidden" indicator would contradict "absent, no placeholder" and
> reveal that hidden data exists.

#### 🔴 Step 16 — Expectation scores per reader

**Issue:** [#10687](https://github.com/OpenAEV-Platform/openaev/issues/10687)

**Problem.** `inject_expectation_score` is indexed as stored, and widgets can filter and aggregate on it.
An expectation is hidden only through its asset (`base_asset_side`):
- per-asset rows of a hidden asset are excluded, including a group's per-asset rows: already per reader;
- the **asset group row** has no asset, so it is never hidden. It carries the stored score, computed
  over every asset (#10588). A `TLP:GREEN` reader gets a group score that includes the RED asset's result.

Same problem as in the REST API, which #10382 solved by recomputing the group verdict for each reader:
`BaseInjectExpectation.visibleScore` is a `@Formula` (`AssetGroupScoreFormula`, SQL run at each read)
that rolls up the group's asset rows left by the marking filter, in the group's validation mode ("all
assets" / "at least one"); untested assets do not count, and with no visible tested asset the group
stays pending. A `TLP:GREEN` reader of the inject page gets the group `SUCCESS` when the only failure
is RED's. A plain Elasticsearch aggregation cannot do that; a script can (option 4).

**Options** (to decide):
1. Hide the group row when any of its assets is hidden for the reader. Index the group's member asset
   ids in a new field with "every one must be visible" semantics (the opposite of
   `linkedAssetFields`). Cheap with the hidden-asset ids. Those readers lose the group row and keep
   the per-asset rows.
2. Score widgets aggregate the per-asset rows instead of the group rows when the tenant has hidden
   assets. Correctly filtered already, but the "all assets / at least one asset" validation modes do
   not map onto a plain aggregation.
3. Accept it as a known gap, linked to #10382, until the dashboard and the UI close it the same way.
   The leak stays in production meanwhile.
4. **Recompute per reader in the search engine, as REST does.** Index on the group row its asset rows
   (asset id, score, untested) with the validation mode and expected score; at query time a Painless
   runtime field (`runtime_mappings` on es8 and es9, derived fields on OpenSearch) recomputes score and
   status from the reader's hidden asset ids, which the read filter already passes to
   `VISIBLE_REFERENCES_SCRIPT`. Every filter, aggregation, sort and returned value on
   `inject_expectation_score` and `inject_expectation_status` goes through that field. Same verdict as
   the inject page. Costs:
   - mapping change and re-feed; the indexing query already joins the child rows (security platforms);
   - a second copy of the `AssetGroupScoreFormula` rule, in Painless: two places to change for the same
     reason, held together by one shared table of cases run against both;
   - wiring the runtime field into the query builder of three engines, the largest unknown (to check:
     OpenSearch derived fields in aggregations and sorts);
   - a script per document on every expectation query, and no index on score or status filters.

   Effort: L, about two to three weeks for one developer, against about one week for option 1.

   **Index maintenance.** Group expectations are a snapshot taken when the inject runs
   (`AbstractTechnicalBehavior`): adding an asset to the group or removing it does not change past
   runs (`AssetGroupService.updateAssetsOnAssetGroup` does not touch expectations), and the next run
   writes and indexes new rows. A marking change on an asset needs no reindex either: hidden asset ids
   are resolved per reader at query time, and the stored child scores do not depend on markings. Two
   points to cover:
   - **Asset deleted**: `fk_asset ... ON DELETE CASCADE` removes its rows in the database, so the REST
     verdict stops counting it, but nothing reindexes the group document, which keeps the deleted
     asset's score, hidden from nobody. `SIDE_CLEANUP_SCRIPT` (three engines) must also remove that
     asset's entry from the group document.
   - **Late child result** (a detection arriving after the run): the group document must be reindexed
     with the new child score. Expected today, since the stored group score is recomputed and saved
     then; to confirm with a test.

   Option 1 has the same maintenance profile: it also indexes the member ids and resolves hidden assets
   at query time, and needs the same cleanup on asset deletion.

**Option 1 against option 4**, for a `TLP:GREEN` reader of a group where only RED failed:

| | Option 1: hide the group row | Option 4: recompute per reader |
|---|---|---|
| Group row on the dashboard | absent; the per-asset rows stay | `SUCCESS` 100 |
| Same as the inject page (#10382) | no: the inject page shows the group `SUCCESS` 100 | yes |
| Score widgets (average, count by status) | correct, without the group row | correct, with the group row |
| Reader who sees every member | unchanged, true verdict | unchanged, true verdict |
| Index | member asset ids on the group row | child scores, validation mode and expected score on the group row |
| Query | one more filter clause, indexed | Painless runtime field on every expectation query; no index on score or status filters |
| Engines | filter clause, like the existing ones | `runtime_mappings` (es8, es9) and derived fields (OpenSearch): to check in aggregations and sorts |
| Duplicated rule | none | `AssetGroupScoreFormula` in SQL and in Painless, kept together by a shared table of cases |
| Reindex on membership or marking change | no | no |
| Asset deletion | cleanup of the member id | cleanup of the child entry |
| Effort | about one week | about two to three weeks |
| Risk | low | medium: three engines, script performance on large tenants |

**Recommended**: option 1 first, as it closes the leak in production fastest: the dashboard code is
merged (#8430), and a `TLP:GREEN` reader gets the RED-driven group verdict today. By the principle
above, the group row is absent for a reader with a hidden member, rather than wrong; the per-asset rows
stay. Option 4 then aligns the dashboard with the inject page, at two to three times the cost and with
a duplicated rule: to schedule if the PO wants both screens to agree. Option 1 does not block it: option 4
replaces its member ids with the child entries, and the cleanup on asset deletion carries over. Option 2
would give a third rule; option 3 leaves the leak.

**DoD**: a `TLP:GREEN` reader never gets a score that counts a RED asset; a check added to §3. What
the test matrix expects for that reader (M20) depends on the option: no group row (option 1), or the
group `SUCCESS` 100 as on the inject page (option 4).

> ❓ **QUESTION** ❓ to PO: which way to go? Option 1 hides the group row where the inject page shows a
> recomputed verdict: is that difference ok, or is option 4 worth its cost?

#### 🔴 Step 17 — Execution status per reader

**Issue:** [#10688](https://github.com/OpenAEV-Platform/openaev/issues/10688)

**Problem.** `EsInject.inject_status` is the stored `injects_statuses.status_name`, indexed as is and
filterable. ADR-024 recomputes the status from the reader's clearance at read time, in the REST paths
only (`InjectVisibleStatusService`), and its cons already warn that filtering on the stored value
leaks it. In dashboards, a filter or breakdown on `inject_status` ("count of PARTIAL injects"), and
the status in a returned inject, show the stored status: a `TLP:GREEN` reader learns the outcome on
RED targets.

**2 points to discuss**:
1. For a reader with hidden assets in the tenant: refuse `inject_status` as a filter or group-by => could we remove "inject status" from the filter => performance issue
2. inject status should be replaced with the visible status, computed like the REST API.

**Recommended**: option 1, by the principle above. A returned inject carries the visible status,
computed as the REST API does (`InjectVisibleStatusService`); a filter or a breakdown on
`inject_status`, which Elasticsearch cannot recompute, is refused for a reader with hidden assets in the
tenant. Excluding the injects (option 2) would hide more than the REST API does.

**DoD**: no widget shows a status the REST API would not show the same reader; a check added to §3.

> ❓ **QUESTION** ❓ to PO: which way to go? Option 1 ok?

#### 🟡 Step 18 — Chained runs: hide by lineage

**Issue:** [#10689](https://github.com/OpenAEV-Platform/openaev/issues/10689)

**Problem.** ADR-026 hides a chained step, and what it found, when it consumed data from a RED asset,
even on a GREEN asset: the attack path rows freeze `marking_levels`, filtered in SQL by
`is_marking_level_set_allowed`. The reader scope hides by asset only, so dashboards still show those
injects, expectations and findings. ADR-026 says it: "Elasticsearch reads stay unfiltered by marking".

**Approach.** No indexing change: the resolver lists the injects whose attack path rows the reader may
not see, with the predicate of `MarkingDimension` (not a copy of it), and the scope excludes them and
their children. Frozen levels: a re-marking does not change a past run, unlike asset markings.

**DoD**: a `TLP:GREEN` reader sees nothing of a step that exists only through RED data; a check added to §3.

#### 🟡 Step 19 — Follow the new findings model (#7848)

**Issue:** [#10682](https://github.com/OpenAEV-Platform/openaev/issues/10682), with step 7c

**Problem.** A finding is now one per type, value and location, with occurrences across injects:
`base_endpoint_side` holds one asset; `base_inject_side`, `base_simulation_side` and
`base_scenario_side` are sets.
- Step 7c (findings on several endpoints) is out of date: the registry entry for findings must be
  rewritten.
- Step 7a ("the first grant key set"): a finding can belong to a granted and a non-granted
  simulation. Which one wins is a question for the #7848 owners.
- Step 7e: deleting an inject nulls its occurrences' inject, so a finding can lose every grant key.
  Should findings be `parentRequired`? Same owners.
- 4 tests of `EngineReadScopeResolverIntegrationTest` fail for that reason: three build a finding on
  two endpoints, one expects BYPASS to clear markings, which `main` removed (#8562).

**DoD**: the registry and the 4 tests match the new model; the #7848 owners' answers are recorded here.

#### 🟡 Step 20 — ADR and documentation

**Issue:** [#10690](https://github.com/OpenAEV-Platform/openaev/issues/10690)

- **ADR**: dashboards filtered by capability, grant and marking, with security resolved in SQL and
  ids passed to Elasticsearch. It records the one-rule decision (§4.5), the sync-lag analysis (§4.6)
  and the SLO from step 22.
- **User documentation** (`docs/`) and **release note**: this is a behaviour change. Users who only
  hold `ACCESS_DASHBOARDS` will see less than today: no assets without `ACCESS_ASSETS`, no findings
  without `ACCESS_FINDINGS`, only their granted scenarios without `ACCESS_ASSESSMENT`, no data of
  assets above their clearance. The OpenGRC snapshot export changes the same way: it now also hides the
  observations of assets above the caller's clearance (observations copy `asset_name` and
  `asset_hostname`, so the whole observation is excluded). Confirm with the OpenGRC side which user
  the export runs as, and that its role holds `SNAPSHOT_OBSERVATION` (and `ACCESS_ASSESSMENT` if it
  must see every scenario).

#### 🟡 Step 21 — End-to-end checks (API tests done; manual checks and Playwright left)

**Issue:** [#10675](https://github.com/OpenAEV-Platform/openaev/issues/10675), with step 12

The rules are covered by API integration tests (list in §3). What is left is to see them through the
product: the manual checks C1–C12 of §3, then the Playwright spec below.

**Playwright** (`openaev-front/tests_e2e/`): possible today, with what CI already provides.
- The e2e job starts a search engine (Elasticsearch 9 by default, now ported), runs with every preview
  feature on (`application-ci.properties`: `openaev.enabled-dev-features=*`, so `MARKING`), and
  logs in the personas `admin` (`TLP:RED`), `manager` (`TLP:AMBER`), `observer` (`TLP:GREEN`).
- Template: `tests/assets/assets-listing.spec.ts`, which already checks these clearances on the asset
  list with `utils/markedAssets.ts` (`createMarkedAssets`, `CLEARANCE_CASES`).
- New spec `tests/dashboards/dashboard-marking.spec.ts`, checks C1–C3:
  1. `beforeAll`, as admin through the API: `createMarkedAssets(suffix)`, then a custom dashboard with
     one "Endpoints" list widget filtered on the suffix. Needs a new `CustomDashboardApiHelpers`
     (`POST /api/custom-dashboards`, `POST /api/custom-dashboards/{id}/widgets`).
  2. For each persona of `CLEARANCE_CASES`: open the dashboard; expect the visible assets with a
     timeout of about 45 s (indexing is asynchronous, every 15 s), then the absence of the others.
  3. `afterAll`: delete the dashboard and the assets.
- Not through the UI: the global search. No screen calls `/api/dashboards/search` (the top bar uses the
  SQL full-text search); `DashboardSearchApiTest` and the parity test cover it.
- Grants (C5, C6) need a scenario run: kept in the API tests rather than in Playwright.

**DoD**: C1–C12 done by hand on one engine, with the date here; the Playwright spec green in CI.

#### 🟡 Step 22 — Performance measurement

**Issue:** [#10691](https://github.com/OpenAEV-Platform/openaev/issues/10691)

Following §4.7 of the design.

- **Data**: a restored **main-environment dump** (the `dev-db-restore` procedure), reindexed, plus the
  generated small / medium / large profiles of §4.7.
- **Readers**: admin (baseline, equal to `main`), a user with every capability and hidden assets, and a
  grant-only user with hidden assets (worst case).
- **Measures**:
  - scope build time (user load, hidden-assets query, `EXPLAIN ANALYZE`);
  - Elasticsearch `took` and `profile` on one widget;
  - endpoint p50 / p95, for a 10-widget dashboard with 1 and 20 concurrent users;
  - the Painless scripts of the reader filter (`VISIBLE_REFERENCES_SCRIPT`: the filters of 7b on asset
    reference fields, and the findings exclusion of 7c): `took` and `profile` with the largest
    hidden-asset list. `params.hidden.contains(v)` is a linear scan of an `ArrayList` per value and
    per document, and the list is copied into every clause. If it is slow: a set built once per
    document, or an indexed count (7c option 2);
  - Elasticsearch query-cache hit rate and heap;
  - the size of the grant and hidden-asset lists.
- Add `@LogExecutionTime` to the dashboard endpoints first (the convention requires it; they lack
  it).

**AC**:
- the numbers are recorded here, per profile and per reader, against the admin baseline;
- they are turned into an **SLO** (e.g. widget p95 within X % of the baseline on the medium
  profile), written in the dashboard ADR (step 20);
- the threshold above which a list fails closed (`terms` limit) is decided;
- 🔴 **check whether the `terms` limit can be reached at all.** Elasticsearch / OpenSearch refuse a
  `terms` query above 65,536 values (`index.max_terms_count`), and `tenantClause` sends every hidden
  asset id of a tenant in each read (and the grant ids in `grantedQuery`). Count, on the `main` dump and
  on the large profile, the hidden assets of the worst reader and the largest grant list. Not reached
  (the likely case, the limit is big): record the maximum seen here and move on. Reached: the review
  of PR #8430 suggested splitting the list into bounded `terms` clauses joined by a `should` (same
  match, no access lost), tested at 10,000 / 10,001 / 65,537 ids; the aggregation `exclude` and the
  script parameter would also need a check;
- if the SLO is missed, the mitigations of §4.7 are planned: scope cache per (user, tenant), an
  indexable hidden-assets query, shorter grant lists.

#### 🟡 Bug 1 — 🪲 `fix(atomic-testing): edit form shows no target asset without ACCESS_ASSETS`

**Issue:** none yet

**Description.** In an atomic testing, the detail view lists the target assets through the atomic
testing's own permission, but the edit form loads them from the asset catalogue, which needs
`ACCESS_ASSETS`. A user allowed to read and edit the atomic testing sees and edits no target.
Scenarios and simulations do not have the bug: their forms use endpoints scoped to the parent.

**Reproducible steps**
1. Edit the role `Manager`: remove `ACCESS_ASSETS`, `MANAGE_ASSETS`, `DELETE_ASSETS`; keep
   `ACCESS_ASSESSMENT` and `MANAGE_ASSESSMENT`.
2. As an admin, create an atomic testing targeting an endpoint `E1`.
3. Log in as Amber and open the atomic testing: `E1` is listed in its targets.
4. Open the atomic testing's edit form, Targets section.

**Expected output.** `E1` is listed, and can be removed (as in a scenario or a simulation).

**Actual output.** No asset is listed. DevTools: `POST /api/endpoints/find` → `403`.

**Additional information.**
- `EndpointContextForAtomicTesting.ts` calls the global `findEndpoints` / `findAssetGroups`;
  `EndpointContextForScenario.ts` / `EndpointContextForExercise.ts` call
  `/api/scenarios/{id}/endpoints/find` / `/api/exercises/{id}/endpoints/find`, checked on the parent.
- Fix: add `/api/atomic-testings/{id}/endpoints/find` and `/asset-groups/find`, checked on
  `ATOMIC_TESTING` READ and limited to the assets the inject references; point the atomic-testing
  context at them. Size S.
- Design: `tech-design-dashboard.md` §1.1–1.3.

#### 🟡 Bug 2 — 🪲 `fix(injects): "Add assets" offered without ACCESS_ASSETS`

**Issue:** none yet

**Description.** The "Add" button of an inject's targets opens the asset picker, which searches the
asset catalogue (`ACCESS_ASSETS`). It is shown to users without that capability, in scenarios,
simulations and atomic testings, and opens an empty picker.

**Reproducible steps**
1. Same role as Bug 1 (no `ACCESS_ASSETS`, `MANAGE_ASSESSMENT` kept).
2. Log in as Amber, open a scenario, edit one of its injects, Targets section.
3. Click "Add assets" (or "Add asset groups").

**Expected output.** The button is hidden or disabled without `ACCESS_ASSETS`.

**Actual output.** An empty picker opens. DevTools: `POST /api/endpoints/search` → `403`.

**Additional information.** `InjectAddEndpoints.tsx` and `InjectAddAssetGroups.tsx` have no ability
check; gate them with `ability.can(ACTIONS.ACCESS, SUBJECTS.ASSETS)`. Size XS.

#### 🟡 Bug 3 — 🪲 `fix(findings): embedded findings rows link to a page the user cannot open`

**Issue:** none yet

**Description.** The Findings tab of a scenario, simulation or atomic testing lists findings through
the parent's permission, but every row links to the finding detail page, which needs
`ACCESS_FINDINGS`.

**Reproducible steps**
1. Edit the role `Manager`: remove `ACCESS_FINDINGS`; keep `ACCESS_ASSESSMENT`.
2. As an admin, run a simulation that produces findings.
3. Log in as Amber, open the simulation, Findings tab: the findings are listed.
4. Click a finding.

**Expected output.** Without `ACCESS_FINDINGS`, the rows are not links (or the link is disabled).

**Actual output.** The browser goes to `/admin/findings/{findingId}` and the page is refused (route
guarded by `ACCESS_FINDINGS`; `GET /api/findings/{id}` → `403`).

**Additional information.** `FindingList.tsx:244` (row `Link`); route `findings/:findingId` in
`admin/Index.tsx` (`ProtectedRoute` on `ACCESS_FINDINGS`). Size XS.

#### 🟡 Bug 4 — 🪲 `fix(assets): asset posture data checked on ACCESS_DASHBOARDS instead of ACCESS_ASSETS`

**Issue:** none yet

**Description.** The asset pages (detail, asset group detail, posture score column of the lists,
security platform detail) load their posture and statistics through
`POST /api/dashboards/adhoc/series`, checked on `ACCESS_DASHBOARDS`. One screen then needs two
capabilities, and the asset data is reachable without the asset capability.

**Reproducible steps**
1. Role A: `ACCESS_ASSETS` without `ACCESS_DASHBOARDS`. Log in, open an endpoint's detail page,
   then its Statistics tab.
2. Role B: `ACCESS_DASHBOARDS` without `ACCESS_ASSETS`. As an admin, copy from DevTools the body of
   the `POST /api/dashboards/adhoc/series` call made by step 1's page; send it as role B.

**Expected output.** Role A sees the posture score and the charts; role B gets a `403`.

**Actual output.** Role A: posture score and charts empty, `adhoc/series` → `403`. Role B: `200`
with the asset's posture data.

**Additional information.** `useExpectationPosture` (`AssetDetail.tsx:136`),
`PostureScoreOverTimeChart` / `InjectsPlayedOverTimeChart` (`AssetDetail.tsx:258-262`),
`usePostureScores` (`Endpoints.tsx:138`).
- **Do not restrict `/adhoc/series` itself**: the default home page (`DefaultHomeDashboard.tsx:70,
  166`) uses it for every user with `ACCESS_DASHBOARDS`, assets or not, and the security platform
  page is reached with `ACCESS_SECURITY_PLATFORMS`, not `ACCESS_ASSETS`.
- Fix: posture endpoints scoped to the resource, which build the widget configuration server-side
  (the browser no longer chooses index and filters): endpoint and asset group checked on `ASSET` /
  `ASSET_GROUP` READ, security platform on `SECURITY_PLATFORM` READ, plus one bulk call for the list
  columns. The asset pages then stop calling `/adhoc`. Size S.
- With `MARKING` on, the dashboard reader filter already limits role B's response to the
  expectations it may read (`ACCESS_ASSESSMENT` or a grant); role A's 403 remains.

Design: §3.1.

#### 🟡 Bug 5 — 🪲 `fix(dashboard): custom home dashboard widgets need ACCESS_TENANT_SETTINGS`

**Issue:** none yet

**Description.** Follow-up of
[OpenAEV-Platform/openaev#8367](https://github.com/OpenAEV-Platform/openaev/issues/8367): the
`/adhoc` endpoints of the default home dashboard now check `ACCESS_DASHBOARDS`, but a tenant's
**custom** home dashboard is still served by `TenantSettingsApi`
(`/api/tenants/{tenantId}/tenant-settings/home-dashboard/{count,average,series,entities,entities-runtime,attack-paths}/{widgetId}`),
checked on `TENANT_SETTING` READ, i.e. `ACCESS_TENANT_SETTINGS`, an administration capability.

**Reproducible steps**
1. As an admin, set a custom dashboard as the tenant's home dashboard.
2. Log in as a user whose role has `ACCESS_DASHBOARDS` but not `ACCESS_TENANT_SETTINGS`.
3. Open the home page.

**Expected output.** The widgets load, as on the default home dashboard.

**Actual output.** The widgets stay empty; `POST /api/tenants/{tenantId}/tenant-settings/home-dashboard/entities/{widgetId}` →
`403`.

**Additional information.** `TenantSettingsApi.java` (`@AccessControl(READ, TENANT_SETTING)` on the
six `home-dashboard/*` data endpoints); same change as [OpenAEV-Platform/openaev#8368](https://github.com/OpenAEV-Platform/openaev/pull/8368). Size XS.

#### 🟡 Bug 6 — 🪲 `fix(dashboard): inject title cannot be picked as a list column, and editing a list drops it`

**Issue:** none yet

**Description.** Found in the manual pass of the test matrix (step 12, 2026-12-21), unrelated to
markings. The column picker of a list widget offers only the fields `GET /api/engine/schemas` returns,
and that endpoint keeps the filterable ones only (`SchemaApi.engineSchemas`,
`.filter(PropertySchema::isFilterable)`). `EsInject.inject_title` is `@Queryable(label = "inject title")`
without `filterable = true`, so it is never offered: an inject list or an expectation list cannot show
the inject title. Worse, the form keeps only the saved columns it finds among the offered ones
(`ListWidgetParameters`, `WidgetColumnsCustomizationInput`), so editing a list that has the column
(created through the API, or before the field stopped being offered) silently removes it on save.

**Reproducible steps**
1. Create a list widget on injects with the columns `inject_title` and `inject_status`, through the API
   (`POST /api/tenants/{tenantId}/custom-dashboards/{id}/widgets`), e.g. with the matrix seed.
2. Open the widget's edit form: "inject title" is not in the available columns.
3. Untick and tick back "inject status", then save.

**Expected output.** "inject title" is offered, and the columns are saved as shown: title and status.

**Actual output.** "inject title" is not offered; after the save the widget's `columns` is
`["inject_status"]` and the list shows the status only. Same for `inject_title` on the expectation list.

**Additional information.** `SchemaApi.java` (`engineSchemas`), `EsInject.java` (`inject_title`),
`ListWidgetParameters.tsx` (columns mapped through the offered ones). Two ways out: the picker lists
every displayable field rather than the filterable ones only (any other non-filterable field has the
same problem), or `inject_title` is made filterable. Of the twelve columns of the matrix seed, only
`inject_title` (inject and expectation lists) is affected. Size S.

---

## 3) End-to-end checks

**Already automated** (API integration tests, run on the three engines):

| What | Test class |
|---|---|
| Capability per type, grants, hidden assets, filters on targets | `EngineReadScopeIntegrationTest` |
| A simulation read through its own grant, atomic testings | `EngineReadScopeGrantIntegrationTest` |
| Real markings: hidden assets, re-marking, raised clearance, security platforms | `EngineReadScopeResolverIntegrationTest` |
| Two tenants, each with its own rights | `DashboardMultiTenantReaderScopeTest` |
| Global search, `MARKING` on and off | `DashboardSearchApiTest`, `DashboardSearchListingParityApiTest` |
| `MARKING` off behaves as `main` | `DashboardMarkingFeatureOffTest` |
| OpenGRC snapshot export | `CursorPagedSearchTest`, `SnapshotObservationServiceTest` |
| Same query on es8, es9 and OpenSearch | `EngineReadScopeQueryParityTest` |

The row ids R1–X3 quoted in steps 7a–7f refer to the former matrix (2026-10); their cases are
in these classes.

### Setup (once, as admin, about 15 minutes)

1. Create three endpoints `A-GREEN`, `A-AMBER`, `A-RED`, marked `TLP:GREEN`, `TLP:AMBER`, `TLP:RED`.
2. Create scenario `S1` targeting the three, launch a simulation of it, wait for its end: it leaves
   injects, expectations and findings on each asset. Create `S2` the same way.
3. Create a custom dashboard "Marking check" with three widgets: an "Endpoints" list, a "Scenarios"
   count broken down by asset, a "Findings" list.
4. Users: `admin` (`TLP:RED`), `manager` (group Manager, `TLP:AMBER`), `observer` (group Observer,
   `TLP:GREEN`), and `granted`: a role with `ACCESS_DASHBOARDS`, `ACCESS_ASSETS`, `ACCESS_FINDINGS`,
   no `ACCESS_ASSESSMENT`, and an OBSERVER grant on `S1` only.
5. Wait 30 seconds: the search engine indexes every 15 seconds.

### Checks

Log in as the user, open the "Marking check" dashboard (unless the step says otherwise), compare.

| # | As | Do | Expect |
|---|---|---|---|
| C1 | admin | Open the dashboard | The three assets, `S1` and `S2` everywhere (baseline, same as `main`) |
| C2 | manager | Open the dashboard | `A-GREEN` and `A-AMBER`; `A-RED` nowhere: not listed, not counted, no bar |
| C3 | observer | Open the dashboard | `A-GREEN` only |
| C4 | observer | Open an inject of `S1` from a list widget | Its targets show `A-GREEN` only |
| C5 | granted | Open the dashboard | `S1`, its simulation, its findings; nothing of `S2` |
| C6 | admin, then granted | Admin removes the grant on `S1`; granted refreshes | `S1` and its data gone |
| C7 | admin, then observer | Admin marks `A-GREEN` `TLP:RED`; observer refreshes | `A-GREEN` and its history gone |
| C8 | admin, then observer | Admin gives the Observer group `TLP:RED`; observer refreshes | `A-RED` appears |
| C9 | observer | Open `S1`, Statistics tab, with the same dashboard | Same as C3: the tab does not widen it |
| C10 | granted | Compare `S1`'s Findings tab with the dashboard's findings count | Same number |
| C11 | observer | Same checks with `MARKING` off (`openaev.enabled-dev-features` without it) | The three assets, as on `main` |
| C12 | observer | Same dashboard on es8, es9 and OpenSearch | Same result (also `EngineReadScopeQueryParityTest`) |

**Not checkable yet**: expectation scores (step 16), execution status (step 17), chained-run lineage
(step 18), observations after a simulation delete (step 15), asset labels "deleted" for a reader without `ACCESS_ASSETS` (step 14).
