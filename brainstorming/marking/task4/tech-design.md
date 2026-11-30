# Task 4 — Handle Side Effects of Asset Markings on Related Entities: Technical Design

**Issue**: https://github.com/OpenAEV-Platform/openaev/issues/8171

**Type**: Full Stack

**Estimation**: [ **L** ]

**Depends on**: 
* [Task 2 — Assign Markings to Groups](../task2/tech-design.md) (`MarkingScopeResolver`),
* [Task 3 — Marking-based Access Control for Assets](../task3/tech-design.md) (asset marking = read filter)

---

# 📋 Context

Task 3 established that a marking on an asset is a **read filter**: a user sees an asset only if
their effective group clearance covers its marking, and an unmarked asset is visible to everyone.

**Task 4 asks what happens when an asset is referenced *indirectly* — through an Asset Group, a
Scenario, a Simulation (`Exercise`), or an Atomic Testing (`Inject`) — rather than opened directly.**

Two options under evaluation:

Task 4 is being explored through two alternative answers to one question: *what does a user see of, and
do with, a parent entity (Asset Group, Scenario, Simulation, Atomic Testing) that holds an asset they
have no clearance for?*

| | [Option 1: fine granularity](#-option-1-fine-granularity) | [Option 2: hide parents](#-option-2-hide-parents) |
|---|---|---|
| **In one line** | The parent stays visible; restricted assets are filtered out of it in depth, including partial/scoped execution | Any parent that holds a restricted asset is completely hidden from that user |


# 🔥 Option 1: Fine granularity

* The parent entity stays visible to every user who could see it before Task 4. 
* Inside it, each restricted
  asset is filtered out everywhere it appears (targets, results, scores, findings, remediations).
* Launches have 2 options:
  * variant A: in **partial/scoped mode**, executing only the targets the resolved actor is cleared for.
  * variant B: in **full mode**, executing all targets, including restricted ones.

**Decision: variant A.**

**Why variant B is ruled out — privilege escalation.** This is a confused-deputy pattern: the user isn't
just seeing a filtered view, they are **causing** an effect on a resource they have zero clearance
on, and the fact that the effect is hidden from them afterward doesn't undo that they triggered it.

# 🫣 Option 2: hide parents

- An **Atomic Testing** (a root `inject`), a **Scenario**, a **Simulation** (`exercise`) or an **Asset Group**
  that holds at least one asset outside the user's clearance is **completely hidden** from that user:
  lists, counts, search, target pickers, and direct URL/API (`404`). Example: an asset group is hidden from
  a `TLP:GREEN` user as soon as one of its members is `TLP:RED`.
- A hidden Scenario or Simulation cannot be launched by that user, so no Exercise is ever created from it
  on their behalf.
- Objects **generated at execution time** (findings, `findings_assets`, expectations, traces, attack-path
  rows) from a hidden parent are hidden too.
- **The user never sets a marking on the Scenario.** The parent is hidden *implicitly*, derived from the
  assets it holds.

| | **Variant-1: derived marking set stored on each parent** | **Variant-2: read-time check through SQL functions** |
|---|---|---|
| **Principle** | Each parent stores the markings of everything it holds, updated on write | No new column: a SQL function per parent (`can_see_scenario(id)`, …) follows the links down to the assets |
| **New columns** | `marking_ids` on every parent and derived table | none |
| **Dynamic asset groups** | ✅ evaluated in Java at write time | ❌ not seen: SQL only knows static members |
| **Kept up to date on write** | the whole chain: groups → injects → scenarios / simulations → findings, … | nothing |
| **Read cost** | none (one-column test) | an `EXISTS` chain on every row, `COUNT(*)` included |
| **Stale-data risk** | a missed update leaves a parent visible → leak | none |
| **Elasticsearch** | ✅ index the same column | ❌ needs a set computed at indexing time |
| **Can express "visible if *any* linked asset is visible"** | ❌ | ✅ |

# Comparison: Option 1 vs. Option 2

* Common ground: filtering the objects generated at execution

> ✅ **Implemented for Option 1 with Solution B.** The need described below is met by the derived
> tables of [Marking the objects linked to an asset](#-problem-2-marking-the-objects-linked-to-an-asset---the-derived-entities):
> a `MarkedTable` shape inside the existing `MarkingDimension`, declared in `MarkingDerivedTables`.
> Its link-rows shape expresses the **ANY** mode below, and its parent-link shape the per-row links.
> The separate `DerivedMarkingDimension` + SQL functions of Variant-2 is only needed for what Option 2 adds
> (ALL links on containers, dynamic groups).

* Pros and cons

**🔥 Option 1: fine granularity**

- ✅ Lower-clearance users keep working with shared scenarios, groups and results: only the restricted
  assets disappear.
- ✅ Scales with markings: each newly marked object hides only itself.
- ✅ Already built on `task4-poc`: execution (launch, relaunch, scheduled runs, the 3 dispatch paths)
  and derived entities (findings, expectations, traces).
- ⚠️ Runs can be partial: higher-clearance viewers need UI hints (who launched it, which targets were
  skipped).
- ⚠️ Stored aggregates (asset-group expectation row, status counts, Elasticsearch) need extra work for
  viewers with less clearance than the launcher.
- ❌ Main risk: one missed read or dispatch path leaks a restricted asset inside a visible parent.

**🫣 Option 2: hide parents**

- ✅ Simple to reason about: a visible parent never holds a restricted asset, runs are never partial,
  aggregates are correct as they are.
- ❌ One restricted asset hides the whole parent, including the author's own work and past
  simulations, and transitively through broad dynamic groups.
- ❌ Gets worse as more objects are marked: each new marked type hides every parent that reaches it.
- ❌ Not built, and costly either way: a marking set to keep up to date along the whole chain
  (Variant-1), or SQL functions blind to dynamic groups (Variant-2). Elasticsearch needs its own set.

> [!TIP]
> 💡💡 **Recommendation: Option 1 Fine Granularity**
>
> Fine granularity (option1) offers more functional potential for future evolution: <br/>As we mark more
> objects we still want end users with clearance to be able to see and act on the platform.

# Option 1: The problems to solve

## 👤 Problem-1/ The user is needed to resolve clearance at inject execution time
None of the entities today carries the author/user. 
When the **OAEV service account is running the inject** matching assets/agent to a payload execution the user 
information is needed. We need the user who initially triggered the run.

### 1-1/ Which user to use?
* The one who created the scenario?
* The one who last updated it?
* The one who scheduled it?
* The one who last launched it?

> **Side note**: Why "last edited/updated user/author" cannot be the resolved actor
>
> If a background job's clearance were resolved from "whoever last edited the Scenario," an unrelated,
> incidental edit — an admin fixing a typo, updating a description — would silently change *whose*
> clearance a future recurring launch inherits.

**SPOILER:** The source of truth (even for scheduled scenario/atomic testing) is always the user who triggered the run. 

### 1-2/ Where to store the user information?

Looking at the life cycle of a scenario/simulation, the common case is `Exercise`.
Looking into atomic testing => `Inject` table.

So the only point where an actor identity can still be captured is at `Exercise`/`Inject` creation
time — after that, it's gone. 

#### Current Flow
Scenario → Exercise, and the Exercise/Inject link for time-based scheduling 

```mermaid
sequenceDiagram
    actor U as Live user (manual) / none (cron)
    participant API as ScenarioApi
    participant JOB as ScenarioExecutionJob (Quartz, cross-tenant)
    participant SVC as ScenarioToExerciseService.toExercise()
    participant EX as Exercise (DB)
    participant IJ as InjectsExecutionJob (Quartz, cross-tenant)
    participant EXEC as Executor (agents)

    alt Manual launch
        U->>API: POST /scenarios/{id}/exercise/running
        API->>SVC: toExercise(scenario, start, isRunning=true)
    else Scheduled recurrence fires
        JOB->>SVC: toExercise(scenario, start, isRunning=false)
    end
    SVC->>EX: save Exercise + copy injects (exercise_id FK, dependsDuration)
    Note over EX: Actor identity, if not captured HERE, is unrecoverable later.
    IJ->>EX: poll findAllShouldBeInRunningState() / getInjectsToRun()
    Note over IJ: No session, no live user — origin(SYSTEM), initiator "scheduler"
    IJ->>EXEC: executeInject() -> executor.execute(...)
    Note over EXEC: This is the moment an asset is actually touched.
```

* When a user launches a scenario, the scenario creates an `Exercise` record.
* Later the `InjectsExecutionJob` background job picks up the `Exercise` to run the inject against an asset.

#### Modified Flow for launching a scenario: LaunchedBy
**What's actually new here — the `scheduled_by` → `launched_by` handoff.** The manual-launch write and
the dispatch-time `MarkingClearanceCacheManager` check are structurally identical to the Atomic Testing
diagram below (same enforcement point, reached via `inject.getExercise().getLaunchedBy()` instead of a
direct field on `Inject`) — no need to repeat them. What's specific to Scenario is the gap between
configuring a recurrence and the `Exercise` it eventually produces, with no live user at either end:

```mermaid
sequenceDiagram
    actor U as Live user
    participant API as ScenarioApi
    participant SCN as Scenario (DB)
    participant SCHED as ScenarioExecutionJob<br/>(cron, no live user)
    participant SVC as ScenarioToExerciseService.<br/>toExercise()
    participant EX as Exercise (DB)

    U->>API: PUT /scenarios/{id}/recurrence
    rect rgba(255, 0, 0, 0.15)
        API->>SCN: scenario.setScheduledBy(currentUser())<br/>*** NEW ***
    end
    Note over SCN: Recurrence configured now — the Exercise it<br/>produces may not exist for days or weeks.

    loop every minute, cross-tenant, no live user
        SCHED->>SCN: recurringScenarios(now) — is this scenario due?
    end
    SCHED->>SVC: toExercise(scenario, start, isRunning=false)
    rect rgba(255, 0, 0, 0.15)
        SVC->>EX: exercise.setLaunchedBy(scenario.getScheduledBy())<br/>*** NEW — no live user exists at this point ***
    end
    Note over EX: From here, dispatch reads Exercise.launchedBy exactly<br/>as shown in the Atomic Testing diagram below.
```

#### Modified Flow for Atomic Testing 

**Where the new writes and the new clearance check land.** Red highlights mark what Task 4 adds; every
other call already exists today.

```mermaid
sequenceDiagram
    actor U as Live user
    participant SCHED as AtomicTestingExecutionJob<br/>(cron, no live user)
    participant API as AtomicTestingApi
    participant FC as FaithfulCopyTransaction<br/>→ TenantScopedTransaction.withSystemClearance
    participant SVC as AtomicTestingService
    participant DUP as InjectUtils.duplicateInject()
    participant INJ as Inject (DB)

    alt Manual launch
        U->>API: POST /atomic-testings/{id}/launch
        API->>SVC: launch(id)
        rect rgba(255, 0, 0, 0.15)
            SVC->>INJ: inject.setLaunchedBy(currentUser())<br/>*** NEW ***
        end
    else Manual relaunch
        U->>API: POST /atomic-testings/{id}/relaunch
        API->>SVC: throwIfNotLaunchable(id)<br/>(checked on what the user sees)
        rect rgba(255, 0, 0, 0.15)
            API->>FC: execute(ctx, relaunch)<br/>*** NEW (#8726) — every marking of the tenant ***
            FC->>SVC: relaunchAsCurrentUser(id)
            SVC->>DUP: duplicateInject(original)
            DUP-->>SVC: new Inject<br/>(content + inject_user + every target, RED included)
            SVC->>INJ: newInject.setLaunchedBy(currentUser())<br/>*** NEW — do not copy old launched_by forward ***
            SVC-->>FC: id of the new inject
            FC-->>API: id, with the user's clearance back
        end
        API->>SVC: findById(newId)<br/>(response under the user's clearance: RED hidden)
    else Scheduled relaunch
        Note over SCHED,SVC: background transaction (TenantScopedTransaction.execute),<br/>already at system clearance: the copy keeps RED
        SCHED->>SVC: relaunch(id, checkLaunchable=false)
        SVC->>DUP: duplicateInject(original)
        DUP-->>SVC: new Inject
        rect rgba(255, 0, 0, 0.15)
            SVC->>INJ: newInject.setLaunchedBy(original.getScheduledBy())<br/>*** NEW ***
        end
    end
```

The manual relaunch is a **faithful copy** (#8726): the new inject keeps every target of the original,
including the ones the user is not cleared for, because a relaunch deletes the original and would
otherwise lose them for everyone. What the user may do is unchanged (`@AccessControl` on the original,
the launchable check on what they see), and the dispatch below still runs only the targets the
launcher is cleared for. See "Copying an inject: the faithful copy" for the mechanism.

What happens to this `launched_by` value once dispatch actually starts — and why reaching
`resolveAllAssetsToExecute` turned out not to be the whole story — is covered next, since it's shared
with the Scenario/Exercise path rather than specific to Atomic Testing.

### 1-3/ When in code to resolve user clearance during execution?

> ⚠️ ⚠️ Execution dispatch has three independent asset-resolution paths, not one!
> And many more to discover...

#### Path 1: Agent-routing dispatch (the path manual testing caught)

`Executor.execute()` calls `ExecutionExecutorService.launchExecutorContext(inject)`
**unconditionally**, before branching into `executeInternal`/`executeExternal`, whenever
`injectorContract.getNeedsExecutor()` is true. That method calls
`InjectService.getAgentsAndAgentlessAssetsByInject(inject)` (`InjectService.java:1111-1126`) — a
**separate, independent** method that builds the real `Set<Agent>` commanded to execute via each agent's
connector/executor instance. Manual e2e validation found this method originally walked
`inject.getAssets()` + expanded `inject.getAssetGroups()` directly off the entity with no marking
awareness at all — the actual cause of the `TLP:RED` agent executing in that test.

```mermaid
sequenceDiagram
    participant EXEC as Executor.execute()
    participant CTX as ExecutionExecutorService.<br/>launchExecutorContext()
    participant ISVC as InjectService.<br/>getAgentsAndAgentlessAssetsByInject()
    participant INJ as Inject (DB)
    participant CONN as Connector instance<br/>(per executor)
    participant AGENT as Real agent

    EXEC->>CTX: launchExecutorContext(inject)
    CTX->>ISVC: getAgentsAndAgentlessAssetsByInject(inject)
    rect rgba(0, 200, 0, 0.15)
        ISVC->>ISVC: resolveLaunchedByClearance(inject)
        ISVC->>INJ: inject.getAssets() + expand inject.getAssetGroups(),<br/>each checked against that clearance before extraction
        ISVC-->>CTX: resolved agents + agentless assets<br/>(restricted assets excluded from both)
    end
    CTX->>CONN: route per executor instance
    CONN->>AGENT: dispatch command
    Note over AGENT: Before this fix, this is the agent that ran the TLP:RED<br/>payload in manual testing — launched_by's clearance<br/>was never consulted on this path.
```

**This is the highest-leverage point for the filter.** It's inject-type-agnostic (any `Inject`,
Scenario-linked or Atomic Testing) and runs before the internal/external split, so filtering here covers
both Scenario/Simulation and Atomic Testing, and however an injector is classified (internal or
external), in one place.

#### Path 2: Expectation / finding computation

`InjectService.resolveAllAssetsToExecute()`, called from `InjectsExecutionJob.executeInject()`
(`InjectsExecutionJob.java:149`) and again from `OpenAEVImplantExecutor.process()`
(`OpenAEVImplantExecutor.java:39`) and `AbstractTechnicalBehavior` (`AbstractTechnicalBehavior.java:94`,
with a fallback to calling it directly for "direct callers" that don't pre-cache). This is the one path
where the marking filter is wired in, and it's correct **for what it feeds**: which assets get
expectation rows, scores, and therefore findings.

```mermaid
sequenceDiagram
    participant EXECJOB as InjectsExecutionJob /<br/>OpenAEVImplantExecutor
    participant ISVC as InjectService.<br/>resolveAllAssetsToExecute()
    participant CACHE as MarkingClearanceCacheManager
    participant EXP as InjectExpectationService

    EXECJOB->>ISVC: resolveAllAssetsToExecute(inject)
    rect rgba(0, 200, 0, 0.15)
        ISVC->>CACHE: findClearance(launchedBy.id, tenantId, bypass)
        CACHE-->>ISVC: MarkingCtx
        ISVC->>ISVC: drop assets whose marking is not in MarkingCtx
    end
    ISVC-->>EXECJOB: filtered AssetToExecute list
    EXECJOB->>EXP: computeAndSaveExpectations(injection, ...)
    Note over EXP: Correct: no expectation, no score, no finding<br/>is ever created for the restricted asset.
```

This explains why the overview didn't show `ASSET_RED` as a target — but it does **not** prevent a
finding on a restricted asset that actually ran, because which asset runs is decided by path 1,
which this path never controls.


#### Path 3: External-push dispatch payload (non-agent connectors)

For an injector classified `isExternal()` (e.g. email, SMS, OpenCTI — not agent-based), `executeExternal()`
builds the published payload via `ExecutableInjectDTOMapper.toExecutableInjectDTO()`. Its `.assets(...)`
is built from `executableInject.getAssetsToExecute()` (the filtered list, cached by `InjectsExecutionJob`
or resolved fresh on the same fallback `AbstractTechnicalBehavior` already uses for direct callers) —
consistent with path 1's filter, since both resolve clearance through the same
`resolveLaunchedByClearance`.

`.assetGroups(...)`, however, is passed through **unfiltered** — a deliberate boundary, not an
oversight. Asset groups carry no marking of their own today (that's US1, still open), so there is no clearance rule to apply to a group reference itself, and the
downstream injector resolves non-endpoint members (e.g. AI targets) from the group independently of the
filtered flat asset list. Emptying `.assetGroups(...)` once `.assets(...)` carries the filtered list
would silently break that AI-target-via-group path, not just de-duplicate it.

```mermaid
sequenceDiagram
    participant EXEC as Executor.executeExternal()
    participant MAP as ExecutableInjectDTOMapper
    participant EI as ExecutableInject<br/>(built by InjectHelper.toExecutableInject())
    participant MQ as RabbitMQ

    EXEC->>MAP: toExecutableInjectDTO(executableInject, ...)
    rect rgba(0, 200, 0, 0.15)
        MAP->>EI: executableInject.getAssetsToExecute()<br/>(falls back to resolveAllAssetsToExecute() if not pre-cached)
    end
    rect rgba(255, 140, 0, 0.18)
        MAP->>EI: executableInject.getAssetGroups()<br/>*** unfiltered by design — groups carry no marking yet (US1) ***
    end
    MAP-->>EXEC: ExecutableInjectDTO
    EXEC->>MQ: publish(injector.getId(), dto)
```


## 🔒 Problem-2/ Marking the objects linked to an asset - the derived entities

The asset row is filtered by the Task 3 rewrite, but the rows that **point at** an asset are not, 
so they can still leak what the asset hides (its id, its existence, a finding's title, an expectation's score…).

### Why the existing rewrite does not cover them

`MarkingDimension.readPredicate()` (`MarkingDimension.java:55`) only ever emits
`is_marking_set_allowed(<alias>.marking_ids)` — a test on a column **of the table being queried**.
It never follows a foreign key. A table is filtered only if it (a) has a `marking_ids text[]` column
(`MarkingFilteringConfig.deriveFromSchema()`) and (b) is listed in `openaev.marking.active-tables`.
Today that is `assets` alone. Objects linked to an asset:

| Table | Link to the asset |
|---|---|
| `agents` | `agent_asset` FK (`Agent.java:62`) |
| `findings_assets` | join table (`Finding.java:135-138`) |
| `injects_assets` | join table (`Inject.java:341-344`) |
| `asset_groups_assets` | join table (`AssetGroup.java:94-98`) |
| `injects_expectations` (technical subtype) | `asset_id` FK (`TechnicalInjectExpectation.java:30`) |
| `asset_agent_jobs` | `asset_agent_agent` / `asset_agent_inject` |

`Endpoint` and the other asset subtypes share the `assets` table (`SINGLE_TABLE` inheritance), so they
are already covered. Which of these tables *should* be marked is a product decision (e.g.
`assets_tags` and `asset_groups_assets` arguably should not — see US1).

### Variant A — Denormalized `marking_ids` column on each linked table

Give each linked table its own `marking_ids text[]` column holding a **copy** of its asset's markings,
and add the table to `openaev.marking.active-tables`. No engine change: the inspector already filters
any table with the column, joins and sub-queries included, using the same predicate.

### Variant B — Derived tables, filtered through the asset (✅ chosen, implemented)

Keep **no** column on the linked table. A table *derived* from assets is filtered by asking whether
the asset row it comes from is visible:

```sql
-- injects_expectations, rewritten
(ie.asset_id IS NULL OR EXISTS (
   SELECT 1 FROM assets a
   WHERE a.asset_id = ie.asset_id
     AND is_marking_set_allowed(a.marking_ids)))
```


- **Always consistent**: the asset is the single source of truth; changing its markings changes what
  every derived row shows, instantly, with nothing to propagate.
- **Costs**: one correlated sub-select per derived table per query; the unmarked fast path
  (`COALESCE(marking_ids,'{}')` on a local column) is lost, and the planner must use the asset PK /
  FK indexes.
- **Writes**: the same predicate on UPDATE/DELETE targets works, but an INSERT of a derived row
  cannot be checked by a WHERE; that stays a service-layer guard (as already stated for markings in
  `MarkingDimension`).

### Comparison

| | A — column copy | B — derived through the asset |
|---|---|---|
| Engine change | none | three shapes of `MarkedTable`, inside `MarkingDimension` |
| Source of truth | duplicated | single (asset) |
| Failure mode | stale/missing copy → leak | none by construction; cost is performance |
| Query cost | local test, GIN-indexable | correlated sub-select |
| Migration/backfill | per table | none |

**B was chosen** (2026-10-06): correctness must not depend on every application
write path remembering to copy a marking. The stream is the one consumer where A would have been
simpler.

> [!TIP]
> 💡💡 **Recommendation: Variant B - Derived tables, filtered through the asset**
>
> MarkingDimension is enriched with several layers of filtering.<br/>
> Each child table is filtered through the parent table (i.e. the asset). The parent table is the source of truth.<br/>
> The developer must explicitly declare the linked tables, and how they are linked.


# Option 1: How to implement: the technical design

## 💾 Data model changes

Four new columns, following one consistent naming convention (`scheduled_by` = who owns/configured
a recurring schedule; `launched_by` = whose clearance gates one specific run):

| Entity | Field | Written by | Live-user path | No-live-user path |
|---|---|---|---|---|
| `Scenario` | `scheduled_by` **(new)** | `PUT /scenarios/{id}/recurrence` → `updateScenarioRecurrence` (`ScenarioApi.java:577`) | current user, on every recurrence create/update | **null** for scenarios generated from an OpenCTI security coverage: `SecurityCoverageService.setRecurrence` (`SecurityCoverageService.java:515`) sets the recurrence directly, with no signed-in user and without going through `updateScenarioRecurrence`. Null resolves to zero clearance at dispatch |
| `Exercise` | `launched_by` **(new)** | `ScenarioToExerciseService.toExercise()` (`ScenarioToExerciseService.java:54`) | current user (manual launch, `ScenarioApi.java:668`, incl. the autonomous/chaining branch at lines 672-682, which is still inside the same HTTP call) | copied from `scenario.getScheduledBy()` (cron creation, `ScenarioExecutionJob.java:117`) |
| `Inject` (atomic testing only) | `scheduled_by` **(new)** | `AtomicTestingService.updateRecurrence()` | current user, on every recurrence create/update | — |
| `Inject` (atomic testing only) | `launched_by` **(new)** | `AtomicTestingService.launch()` / `relaunch()` (`AtomicTestingService.java:231-262`) | current user (manual launch/relaunch) | copied from the original inject's `scheduled_by` (scheduled relaunch, `AtomicTestingExecutionJob.java:101-112`) |

All four are net-new columns — none of them reuse or rename an existing field (in particular, `Inject.launched_by`/`scheduled_by` are distinct from the pre-existing `inject_user`, which keeps its current "last content editor" meaning).

Both `launched_by` columns are nullable FKs to `users` (`ON DELETE SET NULL`), matching the existing
`inject_user` FK pattern (`V2_60__Delete_fk_users_injects.java`). A deleted/deactivated actor resolves
to **zero effective clearance** — any restricted target is skipped, never executed. This is a
deny-by-default fallback consistent with the rest of Task 4's global acceptance principles.

`Inject.launched_by` and `Inject.scheduled_by` only apply to root/atomic-testing injects
(`exercise == null && scenario == null`). A Scenario-linked inject never gets its own copy — its
clearance is resolved through `inject.getExercise().getLaunchedBy()`.

## Interaction with the existing marking bypass (service account) — unchanged

Task 3's read-filtering mechanism (Option C) already has a "sees everything" bypass, used today so
the per-tenant agent/implant service account never loses sight of its own host asset once that asset
is marked. It's worth spelling out precisely, because Task 4's dispatch-time check must **not**
accidentally inherit it.

**Class relationships:**

```mermaid
classDiagram
    class MarkingScopeSupplier {
        <<interface>>
        +clearanceFor(TxCtx) MarkingCtx
        +systemClearanceFor(TxCtx.Restricted) MarkingCtx
    }
    class HttpMarkingScopeSupplier {
        -MarkingClearanceCacheManager clearanceCache
        -UserService userService
        +clearanceFor(TxCtx) MarkingCtx
        +systemClearanceFor(TxCtx.Restricted) MarkingCtx
    }
    class TenantScopedTransaction {
        -systemClearance(TxCtx) MarkingCtx
        +withSystemClearance(TxCtx, work)
    }
    class TenantScopeTransactionAspect {
        -markingScopeFor(TxCtx) String
        -setMarkingScope(String)
    }
    class MarkingClearanceCacheManager {
        -MarkingScopeResolver resolver
        +findClearance(userId, tenantId, bypass) MarkingCtx
        +findSystemClearance(tenantIds) MarkingCtx
    }
    class MarkingScopeResolver {
        +resolve(grantedIds, tenantDefinitions, bypass) MarkingCtx
    }
    class User {
        +isAdminOrBypass() boolean
        +getCapabilities() Set~Capability~
    }
    class Capability {
        <<enumeration>>
        AGENT_RUNTIME_ACCESS
        MANAGE_STIX_BUNDLE
        BYPASS
    }

    HttpMarkingScopeSupplier ..|> MarkingScopeSupplier : implements
    TenantScopeTransactionAspect --> MarkingScopeSupplier : clearanceFor(ctx)\nonce per @Transactional entry
    HttpMarkingScopeSupplier --> User : isAdminOrBypass()\n+ getCapabilities()
    HttpMarkingScopeSupplier --> MarkingClearanceCacheManager : findClearance(userId, tenantId, bypass)
    MarkingClearanceCacheManager --> MarkingScopeResolver : resolve(granted, tenantDefinitions, bypass)
    TenantScopedTransaction --> MarkingScopeSupplier : systemClearanceFor(ctx)\nevery background transaction
    HttpMarkingScopeSupplier --> MarkingClearanceCacheManager : findSystemClearance(tenantIds)\none query, never cached
```

**Runtime flow, both branches:**

```mermaid
sequenceDiagram
    participant ASP as TenantScopeTransactionAspect
    participant SUP as HttpMarkingScopeSupplier
    participant US as UserService
    participant CACHE as MarkingClearanceCacheManager
    participant RES as MarkingScopeResolver
    participant DB as PostgreSQL

    ASP->>SUP: clearanceFor(TxCtx.Restricted[tenantIds])
    SUP->>US: currentUserOrNull()
    US-->>SUP: User (or null)
    alt no user, or scope not Restricted (e.g. AllTenants)
        SUP-->>ASP: MarkingCtx.none()
        Note right of SUP: Fail-closed but admits unmarked rows —<br/>narrower result, never wider.
    else user present
        SUP->>SUP: bypass = isAdminOrBypass() OR has(AGENT_RUNTIME_ACCESS)<br/>OR has(MANAGE_STIX_BUNDLE)
        loop per tenantId in scope
            SUP->>CACHE: findClearance(userId, tenantId, bypass)
            alt bypass == true
                Note right of CACHE: grants query skipped —<br/>"the grants cannot change the answer"
                CACHE->>RES: resolve({}, tenantDefinitions, true)
                RES-->>CACHE: every marking id defined in the tenant
            else bypass == false
                CACHE->>DB: SELECT granted marking ids for user in tenant
                DB-->>CACHE: grantedIds
                CACHE->>RES: resolve(grantedIds, tenantDefinitions, false)
                RES-->>CACHE: expanded ids (highest order per type)
            end
            CACHE-->>SUP: MarkingCtx (cached: userId:tenantId:bypass)
        end
        SUP-->>ASP: union of per-tenant MarkingCtx
    end
    ASP->>DB: set_config('app.current_markings', ctx.toGuc(), true)
    Note over DB: Statement inspector rewrites marked-table queries<br/>against this GUC for the rest of the transaction (Task 3).
```

**Why Task 4 doesn't need to change this, and the guardrail it must follow instead:**

- The bypass exists only inside `HttpMarkingScopeSupplier` — it is the HTTP/agent-callback-specific
  wrapper, not part of `MarkingScopeResolver`'s general contract. `MarkingScopeResolver.resolve()`
  (`MarkingScopeResolver.java:60-62`) just does what its `bypass` argument tells it to; the *decision*
  of what counts as bypass is made entirely by the caller.
- The per-tenant service account (`AgentServiceAccountPrivilegeService`) holds exactly
  `{AGENT_RUNTIME_ACCESS, AGENT_DOCUMENT_ACCESS, INSTALL_AGENT}` — none of which satisfies
  `@AccessControl(Action.LAUNCH)` on the Scenario/Atomic Testing endpoints. It structurally cannot
  authenticate a launch/relaunch/recurrence-update call, so it can never be the value written into
  `launched_by` or `scheduled_by`.
- **Guardrail for implementation**: the dispatch-time check must call
  `MarkingClearanceCacheManager.findClearance(launchedByUserId, tenantId, bypass)` **directly**, with
  `bypass = launchedByUser.isAdminOrBypass()` — it must never route through `HttpMarkingScopeSupplier`,
  which would incorrectly fold in `AGENT_RUNTIME_ACCESS`, a concern that belongs to a different actor
  entirely. (`MarkingScopeResolver` itself is not something Task 4's code calls directly — it's the
  internal collaborator `findClearance()` already delegates to once it has fetched `grantedIds` and
  `tenantDefinitions`.)
- **This is still "live," not a cached snapshot.** `findClearance()` is `@Cacheable`, but that cache is
  evicted on every clearance-*reducing* change — group membership removed, a marking unassigned, an
  order lowered/archived (`MarkingClearanceCacheManager.java:117-170`; Task 2 tech design §3.3). So a
  call at dispatch time always reflects the actor's current group markings; it is not the same thing
  as the resolved-clearance **snapshot on the entity** that this document rules out elsewhere — nothing
  would ever evict a value baked into an `Exercise`/`Inject` column when the actor's groups change,
  which is exactly why that approach isn't safe and this one is.

**The system clearance shares the bypass resolution (#8726).** Background transactions
(`TenantScopedTransaction`) and faithful copies (`withSystemClearance`) run at the system clearance:
every marking of the tenants in scope. It used to come from its own query
(`MarkingDefinitionRepository.findAllIdsByTenantIds`). It now comes from
`MarkingScopeSupplier.systemClearanceFor`, which `HttpMarkingScopeSupplier` implements with the same
`MarkingScopeResolver` bypass branch as `findClearance(…, bypass = true)`: "every marking of a tenant"
has one definition, for a bypassing user and for a job. The definitions of every tenant in scope are
read in one query (`tenant_id = any(?)`), not one per tenant: an `allTenants()` job spans every
tenant, and runs often (`QueueChainingJob`, `AtomicTestingExecutionJob`).

Unlike `findClearance`, `findSystemClearance` is **never cached**. It has no user to key on, so one
entry would be shared by every job of the tenant, and a stale one would hide the rows marked with a
just-created definition from executions until it expired. One indexed read per transaction, whatever
the number of tenants, is the price of always being exact (pinned by `TenantScopedTransactionMarkingScopeTest` and
`MarkingClearanceCacheManagerCachingTest`). The supplier is mandatory there: unlike the aspect, which
falls back to `none()`, a background transaction without it fails rather than silently skipping
marked targets.

## Clearance resolution at dispatch time (launchedBy)

Whichever field is read (`Exercise.launched_by`, `Inject.launched_by`), the rule is the same:

- **Never cache the resolved clearance, only the actor reference.** Clearance is recomputed live from
  that actor's **current** group memberships at the moment of dispatch, reusing Task 2's
  `MarkingScopeResolver`.

- **A stored, deleted, or deactivated actor resolves to zero clearance.** No error, no fallback to
  "run anyway" — every remaining restricted target is simply skipped, same as if the actor had never
  had any group markings.

- This rule must be applied at **each** of the three independent asset-resolution points described in
  ["1-3/ When in code to resolve user clearance during execution?"](#1-3-when-in-code-to-resolve-user-clearance-during-execution)
  above — `resolveAllAssetsToExecute` alone (path 2) was found, during manual e2e validation, to filter
  expectations/findings but not the actual dispatch. Path 1
  (`getAgentsAndAgentlessAssetsByInject`/`launchExecutorContext`) is the primary target; path 3
  (`ExecutableInjectDTOMapper`) covers non-agent external connectors.

- **Resolved by ids, only with `MARKING` on** (#8730). `InjectService.launchableUnderClearance` keeps
  every target when the preview feature is off, without reading the launcher. When it is on, the
  launcher id is read by query (`InjectRepository.findLauncherId`) and the user reloaded in the current
  transaction: the job runs an inject loaded by an earlier transaction, whose lazy simulation and
  launcher cannot be initialised.

Where it applies (`InjectService.resolveAllAssetsToExecute` / `getAgentsAndAgentlessAssetsByInject`):

| Call site | Path | Launch clearance |
|---|---|---|
| `InjectsExecutionJob.executeInject` | 2 (expectations) | ✅ |
| `ExecutionExecutorService.launchExecutorContext` | 1 (agent dispatch) | ✅ |
| `OpenAEVImplantExecutor.process` | 2 | ✅ |
| `ExecutableInjectDTOMapper` (fallback when not cached by the job) | 3 (external push) | ✅ |
| `AbstractTechnicalBehavior` (fallback when not cached by the job) | 2 | ✅ |
| `AttackPathExecutionIngestionService` (`getAttackPathExecution`, `getExecutionIndex`) | attack path | ✅ |
| `InjectService.runChecks` (inject and scenario health checks) | — | ❌ skipped: a health check describes the inject before any launch, so every target counts |

## Derived tables (Variant B)

### Where it lives: inside `MarkingDimension`, not a new `ScopeDimension`

A derived table is "marked" in exactly the same sense as `assets`: same clearance, same
`is_marking_set_allowed`, same rule for reads and writes. So it is not a new dimension, it is a new
**shape** of `MarkedTable`, handled by the existing `MarkingDimension`:

| `MarkedTable` shape | Example | Predicate emitted by `MarkingDimension.predicate()` |
|---|---|---|
| **Own column** | `assets` | `is_marking_set_allowed(t.marking_ids)` |
| **Own frozen levels** (`marking_levels`): a snapshot of a chained run | `attackpath_execution`, `attackpath_finding` | `levelsPredicate(t.marking_levels, t.tenant_id)`, see below |
| **Parent link** (`linkedTo`) — the table points to one marked row | `injects_expectations.asset_id → assets` | `(t.fk IS NULL OR EXISTS (SELECT 1 FROM parent p WHERE p.key = t.fk AND <parent predicate>))` |
| **Link rows** (`throughLinkRows`) — rows of a link table point to it | `findings ← findings_assets` | `(NOT EXISTS (<links>) OR EXISTS (<links> AND <link table predicate>))` |

`<parent predicate>` / `<link table predicate>` are produced by the same method, recursively, so a
chain resolves hop by hop down to the one table that holds `marking_ids`. A separate dimension would
have duplicated the active-table set, the chain validation and the recursion, and the inspector would
only have ANDed two predicates that test the same clearance.

### Snapshot of a chained run: frozen levels (`levelsPredicate`)

A chained run's attack path is not derived through an asset: its visibility depends on its lineage, and it must
not move when an asset is re-marked later (ADR-026, section "Chaining and attack path" below). The engine
freezes the step's marking on the rows it produces, in a `marking_levels text[]` column
(`MarkedTable.LEVEL_COLUMN`). It holds levels, not ids: `TYPE:ORDER` (e.g. `{TLP:4}`), so a row keeps its
meaning when a definition is deleted.

It is a fourth shape of the same `MarkingDimension`: the same clearance, the same rule for reads and writes.
Only the comparison changes, from ids to levels by type and order:

```sql
( COALESCE(cardinality(t.marking_levels), 0) = 0                                     -- (a) unmarked
  OR arraycontained(t.marking_levels, (SELECT marking_allowed_levels()))             -- (b) all covered
  OR ( NOT arrayoverlap(t.marking_levels, (SELECT marking_denied_levels()))          -- (c) none denied,
       AND is_marking_level_set_allowed(t.marking_levels, t.tenant_id) ) )           --     decide per row
```

- **(a) Unmarked.** `NULL` and `{}` are visible to every reader. `COALESCE` is required: `cardinality(NULL)` is
  `NULL`, and the other branches turn a `NULL` row into `NULL`, which would hide every unmarked row.
- **(b), (c) Once per statement.** `marking_allowed_levels()` and `marking_denied_levels()` list the levels
  defined in the scope's tenants that the clearance (`app.current_markings`) covers, and those it does not. They
  are uncorrelated sub-selects, so Postgres runs them once per statement, and most rows are decided by an
  array comparison (`arraycontained` / `arrayoverlap` are the functions behind `<@` / `&&`: JSqlParser, which
  re-reads the predicate, takes `&&` for a logical AND).
- **Reference rule.** `is_marking_level_set_allowed(levels, row_tenant_id)` decides the rest: a row holding a
  level in neither list (its definition was deleted, or the tenants of the scope disagree). For each type in the
  row, the reader must hold a definition of that type, in the row's tenant, whose order is greater than or
  equal to the row's. A level above every remaining definition of its type is covered by the highest. A type
  with no definition left hides nothing. Both list functions decide each level with this function, so the rule
  lives in one place.
- **Tenant.** Only the definitions held in the row's tenant count. A level names no tenant, unlike an id: a
  `TLP:RED` held in tenant A must not cover the `TLP:4` rows of tenant B.

**Which tables.** `MarkingFilteringConfig` detects every `marking_levels text[]` column from the schema. These
tables are always filtered while `MARKING` is on. They cannot be listed in `openaev.marking.active-tables`,
which stays `assets`. Engine state (`workflow_state_entries.chaining_marking_ids`, `step_data._chaining_markings`)
uses other names on purpose: the engine must see every value, so it is never filtered.

**Writes.** The same predicate guards updates. The rows are stamped by the attack path writers and only ever
lowered (`marking_level_set_covers`), never raised (section "Chaining and attack path").

**Tests.** `MarkingDimensionTest` (emitted SQL), `MarkingLevelFunctionsTest` (`NULL` levels, deleted
definition, two tenants, the two lists against the reference function).

### Which tables: a registry in code, not a property

The derived tables are part of the **data model**, not of the deployment, so they live in
`MarkingDerivedTables` (`io.openaev.config`) and nothing is configured for them:

```java
// The links from a parent to an asset (editing them must keep the hidden ones)
public static final List<MarkedTable> LINKS_TO_ASSETS =
    List.of(
        linkedTo("injects_assets", "asset_id", "assets", "asset_id"),                 // (4)
        linkedTo("asset_groups_assets", "asset_id", "assets", "asset_id"));           // (5)

// What a run produces on an asset
public static final List<MarkedTable> FROM_ASSETS =
    List.of(
        linkedTo("findings_assets", "asset_id", "assets", "asset_id"),                // (1)
        throughLinkRows("findings", "finding_id", "findings_assets", "finding_id"),   // (2)
        linkedTo("injects_expectations", "asset_id", "assets", "asset_id"),           // (3)
        linkedTo("agents", "agent_asset", "assets", "asset_id"),                      // (6)
        linkedTo("execution_traces", "execution_agent_id", "agents", "agent_id"));    // (7)
```

Why each entry is needed:

- **(1) `findings_assets`**: the reads that skip the join to `assets` (asset ids, counts), the
  collection rewrite of a finding's assets, and the `EXISTS` of (2).
- **(2) `findings`**: visible when it has no asset, or at least one visible asset. A finding on GREEN
  and RED stays visible, listing GREEN only; a finding on RED only is hidden.
- **(3) `injects_expectations`**: the expectations on a hidden asset (and on its agents) are removed;
  team, player and asset-group expectations have no `asset_id` and stay. Global scores are computed at
  read time (`ResultUtils.computeGlobalExpectationResults`), so they cover the visible assets only.
- **(4) `injects_assets`, (5) `asset_groups_assets`**: Hibernate rewrites a changed `List` with
  `DELETE … WHERE inject_id = ?` then re-inserts what the user sent. Without (4), editing an inject
  silently dropped a target the user could not see (`InjectAssetsMarkingUpdateTest`); with it, the
  `DELETE` only reaches the visible links. Same for static asset groups with (5).
- **(6) `agents`, (7) `execution_traces`**: the API takes any target id
  (`GET /api/injects/execution-traces?targetId=…`, `GET /api/injects/{id}/execution-result?targetId=…`)
  and `Inject` responses embed `inject_status.status_traces`, so the output of a RED agent was
  reachable by anyone who knew its asset id. A trace with no agent is also hidden when its
  `execution_context_identifiers` names a hidden asset (an injector's per-target result: Chunk 4, see "Through an
  injector" below). Traces with no agent and naming no asset (the inject's global traces) stay, except for a
  reader shown `NOT_VISIBLE`.

The inspector itself is unchanged: `MarkingDimension.activeTables()` returns `assets` and its derived
tables, so a statement on a derived table alone (e.g. `findings`) passes the fast gate and is
rewritten; each table of the statement gets the predicate of its shape (table above).

- **One property, one meaning.** `openaev.marking.active-tables` lists only tables that carry a
  `marking_ids` column (`assets`). Activating `assets` filters every table derived from it
  (`MarkedTables.withDerived`); if `assets` is not active, its derived tables stay unfiltered. Listing
  a derived table in `active-tables` fails the startup: it has no marking column.
- **Why the columns are spelled out.** The predicate is generated SQL and must name its join columns.
  Deriving them from the foreign keys was considered and rejected: `injects_expectations` has three
  candidate columns (`asset_id`, `agent_id`, `asset_group_id`), `findings` has no foreign key to
  `assets` at all, some tables have no FK constraint, and "follow every FK to `assets`" would also
  hide `injects` and `asset_groups` (Option 2). A few readable lines tell exactly what SQL is emitted.
- **Checked against the schema** by `MarkingLinkedTablesRowsTest` (every column of the registry
  exists), instead of a startup check.
- **Removed**: the `openaev.marking.linked-tables` property, its `child.fk>parent.key` /
  `table.key<link.fk` syntax and parser, and the startup column check that came with it.

### Copying an inject: the faithful copy

The `TLP:GREEN` user duplicates or relaunches an atomic testing that targets
`ASSET_GREEN` and `ASSET_RED`. Built from what the user reads, the copy only sees `[GREEN]` and
inserts a single link: **the copy silently dropped a target the user could not see**, and a relaunch,
which deletes the original, lost it for everyone (#8726). The same held for every copy: duplicating
a scenario, a simulation or an inject, and launching a scenario (scenario → simulation).

A copy is therefore a **faithful copy**: it keeps the RED target, which the dispatch will not execute
for a `TLP:GREEN` launcher. The seven copy endpoints (atomic testing duplicate and relaunch; scenario
duplicate and launch; simulation duplicate; scenario and simulation inject duplicate) run the copy
through `FaithfulCopyTransaction`, which calls `TenantScopedTransaction.withSystemClearance`:

1. The copy joins the request's transaction; the tenant scope is unchanged (refused if it differs).
2. The persistence context is flushed and cleared, then `app.current_markings` is set to the system
   clearance: every marking of the request's tenants.
3. The copy reloads the original by id, sees `[GREEN, RED]` and writes both links. It returns only
   the id of the copy.
4. The persistence context is flushed and cleared again, and the user's clearance is restored.
5. The controller reads the copy back under the user's clearance: the response shows `[GREEN]`.

What the user may do is unchanged: `@AccessControl` is checked on the original, and the relaunch's
launchable check runs on what the user sees, before the copy. Two rules keep the faithful copy from
becoming a way to read hidden data: only the id comes out, and nothing loaded under one clearance is
reused under the other. `FaithfulCopyCallersArchTest` limits its callers to the five copy controllers;
`FaithfulCopyIntegrationTest` covers the seven copies (stored targets keep RED, responses hide it).
Background copies (the scheduled relaunch, the scheduled scenario → simulation) already run at system
clearance through `TenantScopedTransaction`, so they needed no change.

**A shared service does not widen the request.** `ScenarioToExerciseService.toExercise` scopes its
transaction to the scenario's tenant (`TenantScopedTransaction.setScopeOnCurrentTransaction`), which
also sets the system clearance, as background callers need. It used to do so on HTTP too, so a
manual launch ran the rest of its request at the system clearance. A transaction already scoped to
exactly those tenants is now left as it is (#8726): an HTTP request keeps the user's clearance, and a
faithful copy keeps the system clearance it set.

The autonomous-run endpoints (create, restart, promote) call `toExercise` outside
`FaithfulCopyTransaction`: their simulation is built from what the user can see, so it does not
carry the targets they are not cleared for. Open: route them through `FaithfulCopyTransaction`.

### The SSE stream: rules read from the registry and the JPA mapping

The stream sends, after commit, the entity as the publisher loaded it: no query runs for the reader, so the
SQL rewrite does not apply. The stream applies the same rules in memory, read at startup from the active
marked tables (registry included) and the JPA and JSON mapping. A table added to the registry, or
activated for marking, is filtered on the stream too. Behind `MARKING` and `assets` active, like the SQL.

| Rule | Read from | Example | Decision |
|---|---|---|---|
| own markings | the `marking_ids` column | an asset | sent when the reader holds the markings |
| parent row | `linkedTo(table, fk, …)`, the `@JoinColumn(fk)` field | an agent, an expectation, a trace (through its agent) | sent when the parent row is visible; no parent: sent |
| link rows (*about*) | `throughLinkRows(…)`, the `@JoinTable` field | a finding | sent when it has no link or one visible link |
| listing | a field serialized as ids of a marked or derived entity | `inject_assets`, `asset_group_dynamic_assets` | hidden ids removed |
| embedded | a field serialized whole, objects of a marked or derived table | `inject_expectations`, `inject_status.status_traces` | hidden objects removed |

```mermaid
classDiagram
    class StreamService {
        +listenDatabaseUpdate(BaseEvent)
    }
    class StreamClearanceService {
        +isFiltering() boolean
        +clearanceFor(User, tenantId) MarkingCtx
    }
    class StreamVisibilityService {
        +visibilityOf(BaseEvent, tenantId) StreamVisibility
    }
    class StreamMarkingRules {
        +forEntity(Class) EntityRule
        +forTable(table) RowRule
        +sourceOf(table) RowSource
    }
    class StreamVisibility {
        +visibleUnder(MarkingCtx) boolean
        +payloadFor(MarkingCtx) ObjectNode
    }
    StreamService --> StreamClearanceService : isFiltering() per event, clearanceFor() per reader
    StreamService --> StreamVisibilityService : once per event
    StreamService --> StreamVisibility : per reader
    StreamVisibilityService --> StreamMarkingRules
    StreamVisibilityService ..> StreamVisibility : builds
    StreamMarkingRules --> MarkedTables : registry included
```

- **`StreamMarkingRules`** (bean of `MarkingFilteringConfig`): the rules of each entity class, computed once
  and cached, and where to read a table's markings by id.
- **`StreamVisibilityService`**, once per event: serializes the payload, collects the ids the rules need, and
  reads their markings by id (one JPQL query per table and hop) at system clearance, in the entity's tenant,
  else the event's (an expectation has no tenant).
- **`StreamVisibility`**, per reader: whether their clearance sees the event, and their copy of the payload.
- **`StreamClearanceService`**: whether the stream filters at all, and the reader's clearance (cached).

```mermaid
sequenceDiagram
    participant P as Publisher transaction
    participant S as StreamService (@Async)
    participant V as StreamVisibilityService
    actor R as Reader
    P-->>S: BaseEvent, after commit
    S->>V: visibilityOf(event, tenant)
    V-->>S: StreamVisibility (markings read by id)
    loop each reader
        S->>S: tenant + READ gates, then clearanceFor(reader)
        S-->>R: dropped, or the payload without what the clearance hides
    end
```

- **Fail-closed**: markings that cannot be read (no tenant, parent row gone, read failure) hide the row from
  every restricted reader.
- **Cost**: one indexed read per table and hop for an event with rules; none otherwise, none with `MARKING`
  off.
- **Known limits**: the payload is the publisher's view, so a reader with more clearance may receive a shorter
  list until reload; a reader who loses access gets no event. Both go with the signal-only stream
  (implementation plan, Chunk 5 §3).

Tested by `StreamMarkingRulesTest` (rules per entity, a table out of the registry not filtered).

## Values shown to a reader with less clearance (Chunks 10 and 11)

The marking filter hides rows. It cannot fix a value **computed once and stored**: that value was computed
over every row, hidden ones included. Two such values show on inject screens:

| Value | Stored in | Computed | Filtered for the reader? |
|---|---|---|---|
| Inject status (EXECUTED / PARTIAL / ERROR) | `injects_statuses.status_name` | Once, when the last agent completes (`InjectStatusService.updateFinalInjectStatus` → `InjectStatusUtils.computeStatus`) | No |
| "Distributing inject to N agent(s) across M endpoint(s)" | `execution_traces.execution_message` of an agent-less trace | Once, at dispatch (`ExecutionExecutorService.saveDistributionTrace`) | No: agent-less traces are global |
| End date / duration | `injects_statuses.tracking_end_date` | When the last agent completes | No |
| Per-target status | none, read from the target's traces (`useAgentStatus.ts`) | At read | Yes: `execution_traces → agents → assets` |
| Global score | none, read from `injects_expectations` | At read | Yes: derived table |

So, for a `TLP:AMBER` reader of an inject launched on a RED and a GREEN asset where RED succeeded and GREEN
failed, the row reads: target GREEN, score from GREEN, status **PARTIAL**.

### What `injects_statuses.status_name` stores: the system verdict, unchanged

Options considered:

| | Keeps storing | Pros | Cons |
|---|---|---|---|
| **A. System verdict + recompute at read (✅ chosen)** | The verdict over every executed agent, as today | No migration; background consumers keep their semantics; the launcher and admins read the stored value as is | Every screen displaying the status must recompute; the list filter on status still matches the stored verdict |
| B. Lifecycle only (QUEUING / EXECUTING / PENDING / FINISHED), verdict always computed | No verdict | One truth: the traces | Breaking: enum and API contract (`status_name` read by clients and connectors), ES `inject_status`, every background consumer would recompute; SQL filters and dashboards lose their column |
| C. One verdict per clearance | A verdict per marking combination | Read path stays a join | Combinations grow with the markings; re-marking an asset invalidates them; contradicts "the marked row stays the single source of truth" (`MarkingDerivedTables`) |

**Because** the stored verdict is read by the system, not by a person, and the system acts on every target:

| Consumer | Reads | Needs |
|---|---|---|
| Inject dependencies (`InjectsExecutionJob:312`, condition "Execution") | `parent.getStatus().getName()` not ERROR | The real outcome: a child must not start because a hidden failure is invisible to someone |
| Chaining engine (`InjectExecutionStep:660`) | `isSuccess() \|\| isError()` | That the inject is closed |
| Simulation auto-finish (`ExerciseRepository.thatMustBeFinished`) | `status_name` in SQL | Closed, and ERROR or not |
| Expiration, `InjectHelper` (QUEUING) | Lifecycle values | Lifecycle |
| ES (`InjectHandler` → `EsInject.inject_status`) | `inject_status_name` | Chunk 13 decides |

The stored verdict is the launcher's: targets outside the launcher's clearance were never executed and carry an
`ASSET_CLEARANCE_RESTRICTED` trace, which is not counted (`ExecutionTraceStatus.NOT_COUNTED`). A reader whose
clearance covers every executed target reads the same value as the recompute; only a reader with less
clearance gets a different one.

### Where the status reaches a reader: five places

Every read that shows the status to a person goes through one of these five places, so the recompute goes
there, not endpoint by endpoint.

| # | Place | Screens | Status read from | Recompute | Cost |
|---|---|---|---|---|---|
| 1 | `InjectSearchService.execInjects` + `setComputedAttribute` | Atomic testing list, simulation inject list, injects of an asset / asset group / team / player / organization | Criteria join `inject → status`, `status.name` | One batched JPQL query on the COMPLETE traces of the page's closed injects dispatched to agents | +1 query per page, only when the page holds such an inject |
| 2 | `InjectStatusMapper` (`toInjectStatusSimple`, `toInjectStatusOutput`, `toInjectStatusOutputWithAllTraces`) | Atomic testing header and target results (`InjectResultOverviewOutput`), Execution details, `GET /injects/status`, attack path badge | `status.getName()` | From `status.getTraces()`, loaded in the reader's transaction, so already filtered | None |
| 3 | `AttackPathGraphService.applyExecutionStatuses` → `InjectStatusRepository.findStatusNamesByInjectIds`, and `executionDetail` | Simulation attack path: node status, execution detail panel | JPQL `istatus.name`; the status row | Same batched query as #1 (`InjectVisibleStatusService`); the detail from the status row's traces and E | +1 query per graph, only with such an inject |
| 4 | JPA entity `Inject` serialized (`inject_status`) | Simulation timeline (`GET /exercises/{id}/injects`): ExecutionBoard, ExecutionOverview (error count), ExecutionFlowStrip; the inject edit drawer (`GET /injects/{id}`) and the single-inject responses of `SimulationInjectApi` (activation, trigger, status, teams), which refresh the same front store | Jackson on `InjectStatus.name` | `InjectMapper.toJsonWithVisibleStatus`: the entity is serialized in the reader's transaction, then `inject_status.status_name` is replaced in the JSON, as the stream does (#5). The entity is not changed (#7092) and gets no computed getter; the OpenAPI schema stays `Inject`, so the front and the API types do not change. The `Inject` shape is a public contract (Swagger, collectors), so a smaller output comes with new endpoints ([#9439](https://github.com/OpenAEV-Platform/openaev/issues/9439)) | None: the traces are already loaded for `status_traces` |
| 5 | SSE stream | Live updates of the timeline (`publishInjectStatusUpdate`) | The publisher's payload, built at full clearance | In `StreamVisibility.payloadFor(clearance)`, after `inject_status.status_traces` is pruned for the reader: pure JSON, no query | None |

Not recomputed: the system consumers above, `InjectTestStatus` (a test sent to the user themselves, no asset),
ES and reports (Chunk 13).

All five share one rule, `InjectStatusUtils.visibleStatus` (next section), so they cannot disagree.

### The rule: recompute only when the reader misses agents

The marking filter removes rows without saying it removed any: from inside the reader's transaction, "the traces
are hidden from me" and "there are no traces" look the same. And the stored status is not always computed from the
traces: a manual status update (`SimulationInjectApi` → `InjectStatusService.updateInjectStatus`),
`failInjectStatus` and the simulation stop (`WorkflowEndService` → `finalizeAsError`) set it directly. A rule that
only looks at the visible traces would therefore change what an admin sees, or show "not visible" where nothing is
hidden.

The rule compares the visible traces with a count the marking filter does not hide:
`injects_statuses.status_expected_agent_count` (E), the agents the inject was dispatched to, stored at launch
(`ExecutionExecutorService`: dispatched agents + agents above the launcher's clearance). Null for the injects launched before
`V5_22`, which added the column: the closed ones are backfilled (row 2).

**Why E is exact.** Every agent counted in E ends with exactly one COMPLETE trace of its own: its result, a
`TIMEOUT` written by `InjectsFinalizationJob` when it does not answer, `ASSET_CLEARANCE_RESTRICTED` when it is above
the launcher's clearance, or the dispatch error. A late COMPLETE is stored as an EXECUTION. The only exception is a
close by the platform (`failInjectStatus`, simulation stop), which writes a COMPLETE error trace **with no agent**,
visible to everyone.

With V = the number of distinct agents whose COMPLETE trace the reader sees:

| # | Condition | Shown | Why |
|---|---|---|---|
| 1 | Stored QUEUING / EXECUTING / PENDING / DRAFT | stored | Lifecycle, not a verdict |
| 2 | E is null or 0 | stored | No agent or asset dispatched (manual, mail and SMS, which target users): the marking filter hides nothing. An injector's assets count in E (see "Through an injector"). Injects launched before `V5_22` had no E: `V6_20261120120000000` backfills the closed ones with their distinct agents with a COMPLETE trace, the agents the stored verdict was computed from |
| 3 | V = E | stored | The reader sees every agent: same as the admin, including for statuses set directly |
| 4 | No visible COMPLETE trace counts | `NOT_VISIBLE` | Every agent is hidden: say nothing about them |
| 5 | Otherwise | recomputed from the visible COMPLETE traces, the platform's (no agent) included | Some agents are hidden |

No other shortcut returns the stored verdict. A COMPLETE error of the platform can close an inject whose stored
verdict also counts hidden agents (an injector reporting with no agent while hidden agents already completed: a
hidden EXECUTED plus the platform's ERROR is stored PARTIAL), so it is recomputed with the rest (row 5). V > E means
an agent reported without being dispatched (the callback accepts an agent whose asset is a target, dispatched or
not), so the count no longer proves that none is hidden: row 5 too, not row 3.

Examples, RED admin and AMBER reader:

| Inject | Stored | Admin (V = E) | AMBER |
|---|---|---|---|
| 2 RED agents, both succeed | EXECUTED | EXECUTED (row 3) | `NOT_VISIBLE` (row 4) |
| RED succeeds, GREEN fails | PARTIAL | PARTIAL (row 3) | ERROR (row 5) |
| Status set by hand, no agent | EXECUTED | EXECUTED (row 2) | EXECUTED (row 2) |
| Simulation stopped before the agents answered | ERROR | ERROR (row 5: no agent completed, the platform's trace) | ERROR (row 5) |
| RED succeeds, then the platform closes with an error | PARTIAL | PARTIAL (row 3) | ERROR (row 5) |

`NOT_VISIBLE` is a display value: it is never stored, `status_name` keeps the system verdict.

**Deleted traces.** The rule reads a missing COMPLETE trace as hidden. Two paths delete them, for every reader:

- **Agent deletion**: `execution_traces.execution_agent_id` is `ON DELETE CASCADE`. An agent goes with its endpoint
  or its executor (cascade), when it leaves its endpoint (`orphanRemoval`), or in the Caldera stale-agent cleanup.
- **Retention** (`ExecutionTraceRetentionJob`, off by default): it deleted every trace older than N days, so every
  old inject showed `NOT_VISIBLE` to everyone. It now keeps the COMPLETE traces, one per agent (about one trace in
  six): the evidence the status is computed from. The START / EXECUTION traces and their outputs still go.

After an agent deletion E is unchanged, so every reader, the admin included, sees the status computed from the
remaining targets (row 5), or `NOT_VISIBLE` when none remains. It matches the target list, where a deleted endpoint
no longer shows. The stored verdict keeps the full outcome for the system, the dashboards and the index.
`NOT_VISIBLE`'s tooltip names the reader's clearance only ("A target of this inject is not visible to you: your
marking clearance does not cover it."): the deleted-target case is rare, and naming both causes read as vague.

| Inject, then | Stored | Admin | AMBER |
|---|---|---|---|
| GREEN fails, RED succeeds; the GREEN endpoint is deleted | PARTIAL | EXECUTED (row 5) | `NOT_VISIBLE` (row 4) |
| One RED agent succeeds; its endpoint is deleted | EXECUTED | `NOT_VISIBLE` (row 4) | `NOT_VISIBLE` (row 4) |

Rejected:

- **Lower E when an agent is deleted** (a trigger on `agents`): the admin keeps the stored verdict, but a reader for
  whom the deleted agent was the only hidden one gets it too, with that agent's outcome; a single RED agent deleted
  drops E to 0, and row 2 then shows the stored verdict to everyone.
- **Lower E and keep the deleted agent's markings on the status**, checked against the reader's clearance: exact,
  but a column, two triggers (the endpoint's markings are gone by the time its agents cascade) and a clearance
  check in the four mappers and the batched query, for a history whose target no longer exists.

### Through an injector ([#9967](https://github.com/OpenAEV-Platform/openaev/issues/9967))

An inject whose contract does not need an executor (`injector_contract_needs_executor` false: Nmap, Nuclei, and
the email and SMS injectors) is sent to an injector, which runs it against every target and reports **one** verdict
with no agent. The rule above did not see it: E was 0 (row 2), so a `TLP:GREEN` reader of a Nmap scan launched on a
GREEN and a RED host read the stored EXECUTED. Its global traces ("Resolved targets", the command line, the summary)
and its per-target results, which have no agent, named the RED host too.

| | Through agents | Through an injector |
|---|---|---|
| E | Agents dispatched + agents above the launcher's clearance | Assets sent to the injector (cleared by the launcher), stored at dispatch |
| What proves a target is visible | Its agent's COMPLETE trace | One COMPLETE `INFO` trace per asset, "Sent to the injector", no agent, naming the asset in `execution_context_identifiers`, written at dispatch (`ExecutionExecutorService.saveInjectorTargetsTraces`) |
| V | Distinct agents with a visible COMPLETE trace | Distinct assets named by a visible "Sent to the injector" trace |
| V = E | Stored | Stored |
| V < E | Recomputed from the visible COMPLETE traces (row 5), or `NOT_VISIBLE` (row 4) | `NOT_VISIBLE`: the injector's single verdict covers the hidden targets too, so no verdict of the visible ones exists |

- The "Sent to the injector" trace is `INFO`, so it is not counted (`isNotCounted`): it never changes a verdict,
  stored or recomputed. Assets above the launcher's clearance keep their `ASSET_CLEARANCE_RESTRICTED` trace and
  are not counted in E: they were never sent.
- The trace is hidden from a reader who cannot see its asset by the named-assets rule (Chunk 4, below), on the
  REST reads and in the stream alike, so V needs no extra marking check.
- `throughAgents` reaches the rule from `injector_contract_needs_executor`: on `InjectStatus` for the mappers, as a
  column of the batched query for #1 and #3, from the inject for the stream.

**Chunk 4: traces naming a hidden asset** ([#9902](https://github.com/OpenAEV-Platform/openaev/issues/9902)).
`execution_traces` is registered `linkedTo(agents).alsoNamingAssets("execution_context_identifiers")`: a trace is
hidden when its agent's asset is hidden, or when one of the ids of that array is a hidden asset. Ids of anything
else (users, teams, deleted assets) match no asset and change nothing.

```sql
(<agent predicate>
 AND NOT EXISTS (SELECT 1 FROM assets mka0_assets
                 WHERE mka0_assets.asset_id = ANY(t.execution_context_identifiers)
                   AND NOT is_marking_set_allowed(mka0_assets.marking_ids)))
```

The stream applies the same rule on `status_traces` (`RowRule.namedAssetsProperty`): the named ids are read with
the other asset markings of the event, and a trace fails closed when they could not be read.

**Global traces of a `NOT_VISIBLE` inject.** "Resolved targets", the command line and the injector's summary have no
agent and name no asset, but their text holds the output for every target. A reader shown `NOT_VISIBLE` gets none of
them: `InjectStatusMapper` drops them from the execution details and the complete log, and
`StreamVisibility.showVisibleInjectStatus` from the reader's copy of `status_traces`. A reader who sees every target
keeps them.

| Nmap on GREEN + RED, launched by RED | Admin | `TLP:GREEN` |
|---|---|---|
| Status | EXECUTED | `NOT_VISIBLE` |
| "Sent to the injector" traces | GREEN, RED | GREEN |
| Result naming RED | shown | hidden (Chunk 4) |
| "Resolved targets", command line, summary | shown | hidden (`NOT_VISIBLE`) |

**Injects launched before this change** have no "Sent to the injector" trace, and their E is 0 (set when they
closed, from their agents, or by `V6_20261120120000000`): row 2 shows them the stored verdict and their global
traces. Only their per-target results are hidden, by Chunk 4.

**Inputs per place.** The REST places need E, whether the inject goes through agents, and the agent and named
assets of each visible COMPLETE trace: `InjectStatus` carries E (`@JsonIgnore`, read on the entity) and its traces;
the batched query of #1 and #3 returns `(inject id, trace status, agent id, identifiers)` and `(inject id, status, E,
needs executor)` for the closed injects of the page. The stream (#5) does not need E: it has the publisher's
payload before pruning, so it compares the COMPLETE traces before and after.

### Write path: unchanged

```mermaid
sequenceDiagram
    participant AG as Agent / injector callback
    participant ISS as InjectStatusService
    participant U as InjectStatusUtils
    participant DB as injects_statuses
    participant SYS as Dependencies · chaining · auto-finish · ES
    AG->>ISS: COMPLETE trace (RED: EXECUTED)
    AG->>ISS: COMPLETE trace (GREEN: ERROR)
    Note over ISS: last expected agent completed<br/>(status_expected_agent_count)
    ISS->>U: computeStatus(every COMPLETE trace)
    Note over ISS,U: background, system clearance: RED and GREEN both counted
    U-->>ISS: PARTIAL
    ISS->>DB: status_name = PARTIAL, tracking_end_date = now
    DB-->>SYS: system verdict
```

### Read path: one list page

```mermaid
sequenceDiagram
    actor R as Reader (TLP:AMBER)
    participant API as AtomicTestingApi / SimulationInjectApi / ...
    participant S as InjectSearchService
    participant TR as ExecutionTraceRepository
    participant INS as Statement inspector (marking)
    participant U as InjectStatusUtils
    R->>API: search injects (page of 20)
    API->>S: injectResults(spec, pageable)
    S->>S: page query, joins inject → status (stored PARTIAL)
    S->>S: setComputedAttribute(page): targets, expectations (already filtered)
    alt the page holds a closed inject with E > 0
        S->>TR: COMPLETE traces of those injects (JPQL)
        TR->>INS: select inject, status, agent, E
        INS-->>TR: adds the derived-table predicate:<br/>trace → agent → asset cleared for AMBER
        TR-->>S: [(inject, ERROR, green agent, E = 2)] (RED trace dropped)
        loop each such row
            S->>U: visibleStatus(PARTIAL, E = 2, visible = [ERROR from 1 agent])
            U-->>S: ERROR (0 < V < E)
        end
    end
    S-->>API: rows: target GREEN, score GREEN, status ERROR
    API-->>R: page
```

- **Cost**: one extra query per page, only when it holds a closed inject dispatched to agents: an `IN` over those
  inject ids, one row per COMPLETE trace, on the partial COMPLETE index (see "Measured" below). Never one query
  per row.
- **MARKING preview feature off**: every place shows the stored status, with no query and no recompute
  (`InjectVisibleStatusService`, on the switch the stream uses).
- **Single rule**: `computeStatus(List<ExecutionTrace>)` and `visibleStatus` both delegate to
  `computeStatusFromTraceStatuses(List<ExecutionTraceStatus>)`, so a stored and a recomputed verdict can only
  differ by the traces they see.
- **Nothing visible**: `NOT_VISIBLE` (row 4 of the rule), which says nothing about the hidden targets.
- **Filter on status**: the lists' filter is an SQL predicate on `status.name`, so it matches the stored verdict
  and leaks it ("status = PARTIAL" returns an inject the reader sees as ERROR: a hidden target succeeded), as
  the sort does. To be addressed in [#9538](https://github.com/OpenAEV-Platform/openaev/issues/9538).
  Recomputing it in SQL: see "Filtering and sorting on the reader's status" below.

### Filtering and sorting on the reader's status: server-side impact

**Who uses it.** No screen filters or sorts the inject lists on the status: the status filter is not in
`availableFilterNames` of `InjectResultList.tsx` (atomic testings, simulation overview, asset, asset group, team,
person, organization) nor of `common/injects/Injects.tsx`, and the status column is `isSortable: false`. The
filter and sort exist in the API only (`@Queryable(filterable, sortable, path = "status.name")` on
`Inject.status`), for API clients. Dashboards filter on the status in ES (Chunk 13), not here.

**SQL shape.** The generic `status.name` path is replaced, for the `inject_status` key only, by an expression of
the reader's status:

```sql
CASE WHEN s.status_name NOT IN ('EXECUTED', 'PARTIAL', 'ERROR')
       OR coalesce(s.status_expected_agent_count, 0) = 0 THEN s.status_name     -- rows 1, 2
     ELSE (SELECT <rows 3 to 5 from: count(DISTINCT agent),
                   bool_or(counted success), bool_or(counted error), s.status_expected_agent_count>
           FROM execution_traces t
           WHERE t.execution_inject_status_id = s.status_id
             AND t.execution_action = 'COMPLETE')
END
```

The statement inspector rewrites `execution_traces` inside a WHERE, scalar or EXISTS subquery too
(`TenantStatementInspectorTest`: `whereSubqueryFiltersBothTables`, `scalarSelectSubqueryFiltered`,
`existsSubqueryFiltered`), so the derived predicate is added to each trace:
`t.execution_agent_id IS NULL OR EXISTS (agents → assets AND is_marking_set_allowed(marking_ids))`.

**Cost model.** Unlike the page recompute (20 rows, one query), a filter is evaluated on every row matching the
other filters, not only the page, and twice (page query and `countQuery`). A sort computes it for every row.

| Step | Per closed inject dispatched to agents | Index before the partial COMPLETE index |
|---|---|---|
| Find the traces of the status | every trace of the inject (≈ agents × ~6: START, job retrieval, EXECUTION…, COMPLETE) | `idx_execution_traces_inject_status` |
| Keep COMPLETE | ≈ agents rows | none, filtered after the index scan |
| Marking predicate | per COMPLETE row: 1 PK lookup `agents`, 1 PK lookup `assets`, 1 `is_marking_set_allowed` | PKs |

Rows in flight or without agents cost nothing more (the `CASE` short-circuits).

Order of magnitude, estimated before measuring: a tenant with 10,000 closed atomic testings, 50 agents each →
10,000 × 300 ≈ 3,000,000 index entries read and 10,000 × 50 × 2 = 1,000,000 PK lookups per statement, two
statements per request: likely several seconds, against tens of milliseconds for a filter on the stored status. Recomputing every closed
inject (not only PARTIAL) is what `NOT_VISIBLE` costs here: the subquery can no longer be limited to PARTIAL rows.
A tenant with few agents per inject barely notices.

**Mitigations.**

1. **Pay only when asked**: the expression is built only when the request filters or sorts on `inject_status`;
   every other search is unchanged.
2. **Partial covering index**: `CREATE INDEX ... ON execution_traces (execution_inject_status_id) INCLUDE
   (execution_status, execution_agent_id) WHERE execution_action = 'COMPLETE'`. The scan reads one row per agent
   instead of every trace (÷ ~6). Write cost: COMPLETE rows only (~1 insert in 6) on a hot-write table. Added
   (`V6_20261120110000000__Add_complete_trace_index_on_execution_traces`): it also serves the page recompute.
3. **Split the predicate**: `status = X` becomes `(<rows 1, 2> AND stored = X) OR (<closed with agents> AND
   <subquery> = X)`, so the subquery never runs on in-flight injects or injects without agents.
4. Not available: skipping the recompute for a reader who sees everything. Clearance is an explicit list of
   markings (`MarkingScopeResolver`), not an "all" flag, so "this reader sees every asset" is not known up front.
5. Rejected: storing per-marking verdicts on the status row. Re-marking an asset would make them stale; the marked
   row must stay the single source of truth (`MarkingDerivedTables`).

**Decision**: measured below. Filtering and sorting on the reader's status are not shipped: about 1.5 s per
request, for a filter no screen offers. They wait for a cheaper marking check (conclusion 3). The filter and sort
on the stored verdict leak it: to be addressed in
[#9538](https://github.com/OpenAEV-Platform/openaev/issues/9538)
([ADR-024](../../../adr/ADR-024-inject-execution-status-computed-at-read-from-the-reader-s-clearance.md)).

#### Measured

Setup: a clone of the dev database, PostgreSQL 17 with default settings (`shared_buffers` 128MB, `work_mem` 4MB,
`jit` on), 10,000 atomic testings (80% closed on A agents, 10% in flight, 10% without agent), about 6 traces per
agent, half the assets RED; the statements written by hand in the shape the app emits, with the marking predicate
of `MarkingDimension`. Best of 3 runs, AMBER reader. The admin costs the same: their clearance is an explicit list,
so the marking predicate runs for them too (mitigation 4). Scripts and results:
[`perf-11.11/`](perf-11.11/README.md).

The time is given with JIT as configured (on) and without it, because JIT compilation adds 300–380 ms to any
statement whose estimated cost crosses `jit_optimize_above_cost`, and the marking subqueries are estimated
expensive.

| Statement (ms, JIT on / off) | A = 10, no index | A = 50, no index | A = 50, partial COMPLETE index |
|---|---|---|---|
| **Every read**: extra query, page of 20 | 0.7 / 0.7 | 32 / 3 | 1.9 / 1.9 |
| Extra query, page of 100 | 31 / 2.7 | 323 / 13 | 10 / 9 |
| Extra query, 500 injects (simulation overview, attack path) | 34 / 14 | 362 / 68 | 78 / 46 |
| Filter on the stored status, page + count | 2.5 | 2.8 | 2.6 |
| Filter on the reader's status, page + count | 413 / 415 | 2,228 / 2,219 | 1,562 / 1,507 |
| Same, split predicate (mitigation 3), page + count | 929 / 217 | 1,830 / 1,121 | 1,441 / 776 |
| Same, on candidates only (stored ERROR or PARTIAL), page + count | 2,125 / 1,545 | 3,434 / 2,885 | 2,897 / 2,357 |
| Sort on the stored status | 4.5 | 4.5 | 4.4 |
| Sort on the reader's status | 498 / 204 | 1,406 / 1,096 | 1,044 / 772 |

Insert of 100,000 traces (one in six COMPLETE): 1.10–1.31 s with or without the partial index, the difference
within the noise between runs.

What the plans show:

- **The marking predicate is the cost, not the trace scan.** The filter on the reader's status checks it once per COMPLETE trace of every closed
  inject matching the other filters: 400,000 checks at A = 50 (an `agents` and an `assets` index lookup each,
  2.4M of the 2.43M buffers read), for 500 distinct agents. The predicate sits in an `OR` (`execution_agent_id IS
  NULL OR EXISTS ...`), so PostgreSQL cannot turn it into a join and runs it row by row. The cost grows linearly
  with the COMPLETE traces of closed injects: about 0.75 s per statement at A = 50 with the index, two statements
  per request.
- **The partial COMPLETE index** removes the scan of the non-COMPLETE traces (about 30% of the extra query without
  JIT) and brings the extra query's estimated cost under the JIT threshold, which is most of its time without it. On the filter it
  saves about 30%, the marking checks stay.
- **The split predicate** (mitigation 3) makes the page fast (8–11 ms without JIT): the page stops at 20
  matches. The count still checks every candidate row.
- **The candidates prefilter** is slower: the planner underestimates the rows the `CASE` keeps and picks nested
  loops. Dropped.
- **JIT** dominates the cheap statements whose estimate is high: the extra query on a page of 100 at A = 50 runs
  in 13 ms and compiles for 310 ms.

Conclusions:

1. **Every read** (the reader's status in the lists): fine with the partial COMPLETE index (2 ms for a page of 20,
   10 ms for 100, 46–78 ms for a simulation of 500 injects at A = 50). Without it, JIT can add about 300 ms to a
   page of 100 or a simulation overview. The index is worth adding whether or not the status filter ships.
2. **Filtering on the reader's status costs about 1.5 s per request at A = 50** (0.4 s at A = 10), most of it in the count, for an admin as for
   a restricted reader. Acceptable only for an API filter nobody uses from a screen; not for a screen.
3. **To make that filter cheaper**, the marking check would have to run once per agent rather than once per trace (for
   example: the agents the reader can see, computed once and joined). That changes the shape the statement
   inspector generates, so it is a change to the marking rewrite, not to this filter.

### Read path: inject page, header and execution details

The inject page and the atomic testing header already load the inject's traces, filtered: the recompute is
`visibleStatus(status.getName(), completeTraces(visibleTraces))` in `InjectStatusMapper`, with no extra query.
The execution details tab rebuilds the distribution message from the agents the reader can see (Chunk 10):

```mermaid
sequenceDiagram
    actor R as Reader (TLP:AMBER)
    participant API as InjectApi GET /injects/status
    participant M as InjectStatusMapper
    participant AR as agents (filtered by marking)
    R->>API: injectId
    API->>M: toInjectStatusOutput(status, visible traces)
    Note over M: distribution trace carries<br/>distributed_agent_ids = [RED agent, GREEN agent]
    M->>AR: agents among those ids
    AR-->>M: [GREEN agent] → 1 agent, 1 endpoint
    M->>M: message "Distributing inject to 1 agent(s) across 1 endpoint(s)"
    M->>M: end date = latest visible COMPLETE trace
    M-->>API: InjectStatusOutput
    API-->>R: execution details
```

The agent ids go in `execution_structured_output`, not in `execution_context_identifiers`: Chunk 4 hides an
agent-less trace when that array names a restricted asset, which would hide the whole distribution trace.

### Stream: the reader's copy of the payload (place #5)

The stream payload is the publisher's, built once at full clearance. `StreamVisibility.payloadFor(clearance)`
already removes, per reader, the traces of `inject_status.status_traces` the reader cannot see
(`StreamVisibilityServiceTest`: AMBER keeps the global trace only). The status is recomputed right after, on that
copy:

```mermaid
sequenceDiagram
    participant ISS as InjectStatusService
    participant S as StreamService (@Async)
    participant V as StreamVisibility
    participant U as InjectStatusUtils
    actor R as Reader (TLP:AMBER)
    ISS-->>S: Inject event (status PARTIAL, traces RED + GREEN), after commit
    S->>V: payloadFor(AMBER)
    V->>V: prune listings and embedded rows (existing):<br/>status_traces keeps GREEN + global
    V->>U: visibleStatus(PARTIAL, agents with a COMPLETE before (E) and after pruning (V))
    U-->>V: ERROR (0 < V < E)
    V->>V: inject_status.status_name = ERROR (reader's copy only)
    S-->>R: payload: GREEN only, status ERROR
```

- Pure JSON on the reader's copy: no query, the stored row and the publisher's payload are untouched.
- `payloadFor` is only called for a restricted reader (`StreamService`: `filtersPayload()` and a clearance that is
  not `MarkingCtx.All`); every other reader gets the publisher's payload as is.
- The recompute is one step after the pruning (`StreamVisibility.showVisibleInjectStatus`), a no-op on a payload
  with no `inject_status`: only `Inject` is streamed with its status (`InjectStatusService.publishInjectStatusUpdate`).
- The pruning also drops a trace naming a hidden asset (Chunk 4), and, when the recompute gives `NOT_VISIBLE`, the
  global traces, as the execution details do (see "Through an injector").

### Dashboards

ES indexes the stored verdict (`EsInject.inject_status`), and ES queries apply no marking yet
(`ElasticService`, `TODO issue/3768`). After Chunk 11, the lists and the dashboards disagree for a restricted
reader until Chunk 13. A single verdict per inject cannot be filtered per reader in ES: a dashboard that
respects clearance has to aggregate per-target documents (`EsInjectExpectation.base_asset_side`), not
`inject_status`.

### Chained runs: scope, launcher and dispatch

**Principle.** The launcher's clearance decides what a chained run executes on, as in a classic simulation. The
engine expands the scope at system clearance and applies the deny list. Each step's inject then goes through the
same dispatch gate (`Executor.execute` → `resolveAssetsToExecuteByClearance`). A RED target of a GREEN launcher
is dropped there and traced "Asset not targeted". The expansion is **not** filtered: that would erase the trace.

**Scope rules and their photos** (ADR-025). `workflow_scope_rules`, their launch and end photos (JSON) and the
step templates' `inject_assets` hold asset ids the inspector can't see:

- **Photos** are frozen at system clearance (`ScopeSnapshotService.freezeLaunch` / `freezeEnd`). Otherwise a
  GREEN launcher's photo differs from the system's end photo, and every group reads `MODIFIED_DURING_EXECUTION`.
- **Read:** `hiddenAssetIds` separates "hidden" (exists, not visible) from "deleted". `WorkflowConfigurationMapper`
  and `StepMapper` drop the hidden rules, photo members and template ids. No placeholder.
- **Write:** `WorkflowService` never removes or rewrites a rule on a hidden asset (`applyScopeRules`), keeps the
  hidden ids when realigning templates, and a reset only drops rules whose asset no longer exists.
- **Configured targets:** when the scope resolves no asset and no IP, the step runs on its template's
  `inject_assets` and `inject_asset_groups`. Their markings, group members included, join the step's marking
  (`ScopeSnapshotService.markingIdsOf`). They are read at system clearance, so an evaluation started by a GREEN
  user's request still sees a RED configured asset. They are read live, not from the launch photo: the photo only
  holds the scope's assets.

**Launcher.**

- **Autonomous runs:** create, restart and promote stamp the operator as launcher and copy the scenario through
  `FaithfulCopyTransaction`, so targets the operator isn't cleared for are kept and dropped at the gate.
- **Inject not committed yet:** `InjectService.launcherIdOf` falls back to the loaded inject when the attack path's
  `REQUIRES_NEW` transaction can't see it. Without this, the Attack Path tab is empty for marked assets.
- A missing launcher means zero clearance (fail closed).

**Other decisions.**

- Chaining creates no assets: discovered endpoints are IPs, so no marking policy is needed for created assets.
- No new flag: `MARKING` covers it. With the flag off, nothing is hidden and nothing is propagated, even on a
  run marked before the flag was turned off. `ConditionService` computes no consumed or filter marking, and
  `AttackPathMarkingLevels` freezes no level, whatever marking a step readied earlier carries.
- A conditional step on a hidden finding gets no special handling: it follows the "not targeted" trace.
- The execution and findings pages are shared with time-based simulations, so they're already filtered through
  derived tables.
- The engine-only tables (`steps` READY/RUN, `workflow_state*`, `step_delay_queue`) have no endpoint.
  `ConditionOutput.value` is what the author typed.
- The export drops asset rules and `inject_assets`, and the audit log tracks no asset.

**Tests.** `ChainedRunDispatchParityTest` (expansion, photos, read and write as GREEN, autonomous copy, reset),
`ChainedRunMarkingFlagOffTest`, `ChainedRunInheritedMarkingFlagOffTest` (a run marked before the flag was turned
off), `ChainedRunInheritedMarkingTest` (empty scope with a RED configured asset, GREEN request),
`InjectLaunchClearanceOutsideSessionTest`, `AutonomousRunScenarioRequestScopeTest`,
`ScopeSnapshotServiceTest`, `WorkflowServiceTest`, the mapper tests.

**Open.**

- Statistics on dashboards (aggregates built from unmarked tables).
- The admin / bypass case.
- A full run of a conditional step asserting that no RED value leaks.
- One integration test per autonomous entry point with a GREEN operator.
- `extractScopeStateSeed` puts hidden ids into the engine state. It's engine-only, and the gate still blocks them.
- The agentless "not targeted" trace is keyed by asset id. That's classic behaviour; fix it once for both.

### Chaining and attack path

**Problem.** A chained step exists only through the data it consumed. A scan on a `TLP:RED` asset finds
`10.0.0.5`; a later step on a `TLP:GREEN` asset targets it. That step, and what it finds, reveal what the RED
scan found: a GREEN reader must not see them, although every asset they touch is GREEN. Visibility depends on
the step's **lineage**, not on one asset.

**Why a copy, not a derived table.** The derived tables above follow one foreign key to one asset. Lineage is
transitive (every value consumed by every ancestor step), and a value found by several steps is as visible as
its least restricted producer. Deriving it at read would walk the run's history on every graph read. A chained
run is also a snapshot (ADR-006): its visibility must not move when an asset is re-marked later. So the engine
computes the marking once, when it creates the step, and freezes it on the rows the run produces.

**The rule.**

```
marking(step)  = ∪ marking(each value it consumed)          mappers (ConditionService.tryAddBatch)
               ∪ marking(its target)                        launch photo of the asset, or the markings of a discovered IP,
                                                            or, with no scope target, its configured assets and groups (live)
               ∪ lowest level of values that opens its filters
marking(value) = least restrictive marking among the steps that produced it (lowered, never raised)
```

A consumed value takes the marking of where its mapper read it. A value from a correlated tuple takes the
tuple's own marking, which is kept apart from the input entries (`WorkflowStateEntries.Correlated.markingIds`).
A value from a pool takes the marking of its input entry in that pool (GLOBAL, else LOCAL). When there is no
input entry, it takes the union of the tuples that hold it (`WorkflowStateEntries.markingOfValue`). A pool no
mapper reads adds nothing: a RED 445 in the local pool does not raise a GREEN 445 read from the global pool.

**Where the marking lives.**

| Where | Holds | Filtered | Scrubbed on definition delete |
|---|---|---|---|
| Launch photo, `ScopeRuleSnapshot.AssetSnapshot.markingIds` | Each scope asset's marking at launch | No | No |
| `workflow_state_entries.chaining_marking_ids` | Marking of each value (global and local pools) | **Never**: the engine must see every value | No (not named `marking_ids`) |
| `step_data._chaining_markings`, `_chaining_hash` | The step's marking; the hash to find an executed step again | No | No |
| `attackpath_execution.marking_levels`, `attackpath_finding.marking_levels` | The step's marking frozen as `TYPE:ORDER` levels (e.g. `TLP:4`); a finding keeps the least restrictive of the steps that found it | **Always** while `MARKING` is on (`is_marking_level_set_allowed`), not in `active-tables` | No: a level outlives its definition |

`openaev.marking.active-tables` stays `assets`: `MarkingFilteringConfig` detects `marking_levels` columns and
always filters them while the flag is on.

**Run: compute, freeze, stamp.**

```mermaid
sequenceDiagram
    participant L as Launch
    participant WS as WorkflowService
    participant SS as StepService
    participant CS as ConditionService
    participant IES as InjectExecutionStep
    participant ST as Workflow state
    participant AP as Attack path ingestion
    L->>L: launch photo: scope assets with their markingIds
    WS->>SS: readySteps(template)
    SS->>CS: checkCondition
    CS-->>SS: batches + markings of consumed values and filters (hash without marking)
    SS->>IES: expandTargetBatches
    IES-->>SS: + target marking (asset: launch photo, else live, or discovered IP: its value marking)
    SS->>SS: READY step, step_data += _chaining_markings, _chaining_hash
    IES->>AP: onRun: execution rows, marking_levels = levelsOf(step marking)
    IES->>ST: syncState(outputs, step marking): insert new values, lower stored ones if strictly lower
    IES->>AP: copy findings: stamped, lowered on conflict (marking_level_set_covers)
```

**Lowering: the same value found again by a less restricted producer.** No step runs again: the marking is
out of the execution hash, and a step with no mapper hashes a marking-only input as no input (`fallbackHash`).
While markings are tracked, `ConditionService.tryAddBatch` keeps the combinations already executed.
`StepService` sets them aside before the target expansion, so a target found since does not run them. It
compares their marking, then drops them before the rate limit counts them. This holds for every action,
including audience-centric steps that commit the combination hash itself. With the flag off, the combination
dedup is unchanged.

```mermaid
sequenceDiagram
    participant ST as Workflow state
    participant WS as WorkflowService
    participant SS as StepService
    participant IES as InjectExecutionStep
    participant AP as Attack path ingestion
    Note over ST: GREEN step finds V, stored RED: V lowered to GREEN
    WS->>SS: readySteps(consumer template)
    SS->>SS: hash already committed: no new step
    SS->>SS: executed step found by _chaining_hash, new marking strictly lower?
    SS->>IES: replaceMarking (one transaction per step, step row locked, marking checked again)
    IES->>IES: step data: _chaining_markings replaced
    IES->>ST: lowerMarkingOfState: stored values lowered, nothing inserted, no local state created
    IES->>AP: last: execution levels replaced, linked findings lowered and all re-stamped, graph version bumped
    SS-->>WS: markingLowered
    WS->>WS: evaluate the templates again, at most one pass each
```

**Engine changes.**

- `ConditionService`: unions the consumed values' markings and the filter contribution; the hash excludes the
  marking.
- `ConditionService`: reads each mapper value's marking from its source (tuple, or the pool it reads); computes
  nothing while the flag is off.
- `InjectExecutionStep.expandTargetBatches`: adds the target's marking, read from the launch photo
  (`ScopeService.getLaunchMarkingsByAssetId`), or with no scope target from the configured assets and groups
  (`ScopeSnapshotService.markingIdsOf`, system clearance). It bakes `_chaining_markings` into the step data,
  and refuses to create a step whose marking cannot be baked (fail closed). `ChainingMarkings.fromJson` throws
  on a marking it cannot read, instead of reading it as unmarked.
- `WorkflowStateEntryRepository`: inserts with `ON CONFLICT DO NOTHING`, then lowers the stored rows with
  `lowerMarkingOfInputs` / `lowerMarkingOfCorrelated` (`marking_set_covers`). Only the rewritten rows are
  locked, in id order, so concurrent lowerings cannot deadlock. A lowering (`lowerMarkingOfState`) runs only
  the update.
- `StepService` / `WorkflowService`: find executed steps by `_chaining_hash`, replace their marking in one
  transaction per step, re-evaluate.
- Attack path writers: stamp `AttackPathMarkingLevels.levelsOf` (ids with no definition left add no level, and
  nothing is frozen while the flag is off). `AttackPathFindingWriter` lowers with `marking_level_set_covers` and
  re-stamps every linked finding, so the link to an execution that becomes visible reaches the delta.
  `replaceStepMarking` runs in the caller's transaction: the graph commits or rolls back with the step and its
  state, and the version event is sent after the commit.
- Reads: `MarkingDimension.levelsPredicate`. `NULL` levels are unmarked. Held definitions count only in the
  row's tenant. The allowed and denied levels are computed once per statement. The delta counter cache key
  includes the reader's clearance.
- Migration: the three `ADD COLUMN` locks are taken together with `NOWAIT` and a bounded retry
  (`MigrationTableLocks.runLocked`).

**Behaviour.**

| Case | Result |
|---|---|
| RED producer first or GREEN first | Same end state: the value and its consumers end GREEN; no step runs twice |
| GREEN → RED → GREEN | The last stage is RED (transitive) |
| Asset re-marked during or after the run | No change for a scope asset: its marking comes from the launch photo. A configured target (empty scope) is read live when the step is created |
| RED tuple holding a port a GREEN producer lowered | The port read alone stays GREEN; a consumer of the tuple stays RED |
| Marking definition deleted | Rows keep their level; a level above every remaining definition of its type is covered by the highest; a type with no definition left hides nothing |
| `MARKING` off | Nothing computed, stamped or filtered, even for steps readied while it was on |
| Rows written before the change | Unmarked: reset and relaunch the simulation |

**Known limits.**

- **Findings menu**: `findings` still follows the location asset only. A finding found on a GREEN asset by a RED
  chain is visible there.
- Authored IPs and domains of the scope contribute no marking.
- The filter contribution is pool-wide per key: over-restrictive, fail-closed.
- Two markings of unrelated types: the stored one is kept (order-dependent, fail-closed).
- Lowering is re-propagated at most one pass per template: beyond, the higher marking stays (fail-closed).
- Elasticsearch reads (dashboards) are not filtered by marking (issue #3768).

### Findings: propagating `marking_levels` (issue #9978)

> Proposal, not implemented. Builds on the findings model of #7848 (PR #10367) and on the attack path design above
> (ADR-026). To agree with the #7848 owners before coding.

**Gap.** After #10367, a finding is visible when its location asset is (`findings` → `finding_locations` →
`assets`, derived). It never asks *how* the finding was found: a RED chain's finding on a GREEN asset is hidden in
the attack path but visible in the Findings menu and on the asset page.

**Model.**

| Table | One row per | Marking |
|---|---|---|
| `finding_locations` | Asset, user or unknown place, shared by its findings | Unchanged: derived, `linkedTo` assets |
| `finding_occurrences` | Detection of a finding by an inject | **`marking_levels`**: frozen at detection |
| `findings` | Value at a location, shared across simulations | **`marking_levels`**: least restrictive level of its occurrences |

`findings` and `finding_occurrences` leave `MarkingDerivedTables` (a table has one shape). Their `marking_levels`
columns are detected from the schema and always filtered while `MARKING` is on, like `attackpath_*`.
They use the same predicate (`MarkingDimension.levelsPredicate`):

- **Unmarked:** `NULL` and `{}` both mean unmarked and visible to every reader. An unmarked occurrence or finding
  needs no write.
- **Tenant:** a level is covered only by a definition the reader holds in the row's tenant.
- **Cost:** the reader's allowed and denied levels are computed once per statement (`marking_allowed_levels()`,
  `marking_denied_levels()`), not once per row. This matters for the Findings list pages.

**The rule: one formula, no branch on the simulation type.**

```
path(occurrence)    = marking of the chained step that ran the inject      // {} for a time-based inject, or flag off
marking(occurrence) = levelsOf( marking(location asset) ∪ path(occurrence) ) // {} for a user or unknown location
marking(finding)    = lowest( marking(o) for each occurrence o )           // attached or detached
```

| Case | Occurrence | Finding in the menu, GREEN reader |
|---|---|---|
| Time-based, finding on a RED asset | `TLP:4` | Hidden (as today) |
| Time-based, user or unknown location | `{}` | Visible (as today) |
| Chained step marked RED, finding on a GREEN asset | `TLP:4` | **Hidden** (today: visible) |
| Same finding also found by a GREEN time-based scan | `TLP:4` and `TLP:2` | Visible: lowest wins; the RED occurrence stays hidden |

**Write paths.**

```mermaid
sequenceDiagram
    participant OP as Output processor
    participant REC as FindingRecordingService
    participant DB as finding_occurrences and findings
    participant IES as InjectExecutionStep.replaceMarking
    OP->>REC: recordFindingsByInject(inject, detections)
    REC->>REC: path = ChainingMarkings.fromJson(data of the inject's step), if any
    REC->>REC: levels = levelsOf(location asset markings + path)
    REC->>DB: INSERT occurrence with marking_levels (same transaction)
    REC->>DB: new finding takes them, existing finding lowered (marking_level_set_covers)
    Note over IES,DB: a chained step's marking is lowered later, in StepService's per-step transaction
    IES->>IES: step data, then its values in the state (lowered, nothing inserted)
    IES->>DB: lower the occurrences of the step's inject, then their findings
    IES->>IES: attack path last (replaceStepMarking: graph version row locked until commit)
```

- **Fail closed.** The levels are written by the occurrence's `INSERT`, never by a later pass.
- **Unreadable path fails.** `ChainingMarkings.fromJson` throws when the step data holds a
  `_chaining_markings` it cannot read. The recording fails with it: it never records the occurrence as unmarked.
- **Path lookup.** Findings are recorded by the output processors, not by the chaining engine, so the recording
  path resolves the step from the inject. `findStepIdByInjectId` scans every step: use the shape of
  `findStepIdActiveByInjectId` instead (inject → workflow of its simulation → its steps, so a time-based inject
  reads no step), without the status filter, since an ended step still has its marking.
- **One transaction for lowering.** `replaceMarking` runs in the caller's per-step transaction, under the step's
  row lock (`StepService.replaceMarkingOfExecutedSteps`). The lowering of occurrences and findings runs in it as
  well, before `replaceStepMarking`, so the step, the state, the graph and the Findings menu commit or roll back
  together, and the graph version row stays locked as briefly as possible.
- **Backfill.** Occurrences take their location asset's current levels, findings the lowest: visibility
  unchanged. Rows on an unmarked asset, a user or an unknown location keep `NULL`. `findings` is a growing table:
  the backfill follows ADR-023 (`WalLagPacer`), and the `ADD COLUMN` locks are taken with
  `MigrationTableLocks.runLocked`, as the attack-path migration does.
- **Deleted definitions.** Levels outlive them, as for `attackpath_*`.

**Decision to take: re-marking a location asset.** Frozen levels make the Findings menu a snapshot: re-marking an
asset RED no longer hides the findings already detected on it, which it does today for time-based simulations.

| | (a) Full snapshot | (b) Freeze the path, follow the asset (recommended) |
|---|---|---|
| Rule | Levels fixed at detection | On an asset marking change, its occurrences become `levelsOf(new asset marking) ∪ path levels`, findings recomputed |
| Fits ADR-026 | Yes | Yes: the path, which RED data led there, stays frozen |
| Findings menu | Regression: no longer follows the asset's access policy | Same as today |
| Cost | None | A `finding_occurrence_path_levels` column (unfiltered: not named `marking_levels`), a hook on asset marking updates in `AssetService` |

**To check.**

- `StreamMarkingRules` / `StreamVisibility`: a `Finding` row rule on `marking_levels` (today the stream compares ids).
- Lowering with a native `UPDATE` bypasses the listener chain: a finding that becomes visible sends no stream
  event and is not reindexed. Either emit the events explicitly, or lower through the session.
- The cost of resolving the step on every recording (JSONB path query), or pass the step down from the chaining path.
- Elasticsearch (dashboards) stays unfiltered (#3768).

**Scope.** Migration (two columns, backfill), `MarkingDerivedTables`, `FindingRecordingService` and
`FindingOccurrenceService`, `InjectExecutionStep.replaceMarking`, `AssetService` for (b), stream rules, tests (RED chain
on a GREEN asset, GREEN and RED occurrences of one finding, lowering, asset re-marked, simulation reset, flag off).
