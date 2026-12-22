# ADR-026: Chained runs freeze the propagated marking on the attack path

|  |  |
| --- | --- |
| Status | Proposed |
| Related | https://github.com/OpenAEV-Platform/openaev/issues/9975 |
| Design docs | [`brainstorming/marking/task4/tech-design.md`](../brainstorming/marking/task4/tech-design.md) (section "Chaining and attack path") |
| Builds on | [ADR-006 — Workflow scope rule execution snapshot](./ADR-006-workflow-scope-rule-execution-snapshot.md), [ADR-009 — Marking-based access control](./ADR-009-marking-based-access-control.md), [ADR-016 — Marking side effects on related entities](./ADR-016-marking-side-effects-on-related-entities.md), [ADR-025 — Marking on chaining's stored asset references](./ADR-025-marking-on-chaining-stored-asset-references.md) |
| Amends | ADR-016 (Variant A, copy, rejected) and ADR-025 (Option C, copy, rejected), for the attack path of a chained run only |
| Amended by | [ADR-027 — Chained runs keep every incomparable marking path on the attack path](./ADR-027-chained-runs-keep-every-incomparable-marking-path-on-the-attack-path.md): incomparable markings are all kept, as paths |

## 1. Context

ADR-016 filters data derived from a marked asset **through the asset**, and rejects copying the marking: "a
marking copied by application code is a marking someone will forget to copy". ADR-025 keeps that rule for
chaining's scope rules.

Both assume a row comes from one asset. A chained step does not: it exists because of the data it consumed. A
scan on a `TLP:RED` asset finds `10.0.0.5`, a later step on a `TLP:GREEN` asset targets it. That step and what
it finds reveal the RED scan's result, so a GREEN reader must not see them, though every asset they touch is
GREEN. Their visibility depends on their **lineage**: every value consumed by every ancestor step. A value found
by several steps is as visible as its least restricted producer.

A chained run is also a **snapshot** (ADR-006): what it did, and who may see it, is fixed when it runs.

## 2. Decision drivers

1. **No leak through lineage**: a row produced from restricted data is hidden, even on a visible asset.
2. **Snapshot**: re-marking an asset, or deleting a marking definition, does not rewrite a past run.
3. **Read cost bounded per row**: the graph and its delta polling must not walk the run's history.
4. **Same result whatever the order of execution** (RED producer first or GREEN first).
5. **ADR-016 stays the rule everywhere else.**

## 3. Considered options

### Option A: derive at read from stored asset references

Carry source asset ids, record them in link tables, add a "visible only if every source is visible" shape.

**Pros**: the asset stays the only place a marking lives; re-marking is live.
**Cons**: lineage is recursive, which a per-hop predicate cannot express: flatten it into link rows, or walk it on
every read (driver 3). "Least restricted producer" needs per-value at-least-one semantics. Re-marking rewrites
past runs (driver 2).

### Option B: propagate the marking in the engine, freeze it on the attack path rows

The engine computes each step's marking when it creates it, and the attack path rows store it.

**Pros**: one own-column predicate per row (driver 3); fixed at run time (driver 2); computed where the lineage
is already known.
**Cons**: a copy that every writer must stamp and the lowering must reach.

### Option C: hide the whole simulation

ADR-016's Option 2. Rejected: one RED scan would hide what a GREEN reader is cleared for.

### Option D: do nothing

Rejected: a GREEN reader sees the steps and findings of a RED chain (driver 1).

## 4. Decision

We choose **Option B**, the only option that hides by lineage (driver 1) while keeping the run a snapshot
(driver 2) at the read cost of one predicate (driver 3).

- **The rule.** `marking(step)` = ∪ markings of the values it consumed, of its target, and the lowest level of
  values that opens its filters. `marking(value)` = the least restrictive marking among its producers. A consumed
  value takes the marking of the place its mapper read it from: its correlated tuple, or the pool it reads.
- **Snapshot of the target.** The target's marking is read from the launch photo of the scope
  (`ScopeRuleSnapshot.AssetSnapshot.markingIds`): a change during or after the run never applies. A step whose
  scope resolves no target runs on its configured assets and groups: their markings are read when the step is
  created, at system clearance.
- **Engine state is never filtered.** `workflow_state_entries.chaining_marking_ids` and `step_data._chaining_markings`
  are not named `marking_ids`: the inspector cannot filter them and the definition-delete cleanup ignores them.
- **Attack path rows freeze levels, not ids.** `attackpath_execution.marking_levels` and
  `attackpath_finding.marking_levels` hold `TYPE:ORDER` levels (e.g. `TLP:4`), filtered by
  `is_marking_level_set_allowed`: `NULL` is unmarked, and a level is covered only by a definition the reader
  holds in the row's tenant. A level outlives its definition, so deleting a definition never rewrites or
  hides a past result. These tables are always filtered while `MARKING` is on: `openaev.marking.active-tables`
  stays `assets`.
- **Lowered, never raised, never re-run.** When a less restricted producer finds the same value, the steps that
  consumed it take the lower marking (`marking_set_covers`, `marking_level_set_covers`), and so do their rows. The
  marking is out of the execution hash: no step runs twice. A step, its state values and its attack path rows are
  lowered in one transaction.
- **Fail closed.** A step whose marking cannot be baked is not created, and a marking that cannot be read is
  refused, never read as unmarked. Incomparable markings keep the stored one.
- **Scope.** Only the attack path of chained runs. Everything else stays derived through the asset (ADR-016).

## 5. Consequences

### Positive

- A GREEN reader never sees a step, an execution or a finding that exists only through RED data.
- Reading the attack path costs the same as reading assets.
- A chained run reads the same way later: re-marking an asset or deleting a definition changes nothing.
- No configuration to maintain: frozen-level tables are detected from the schema.

### Negative / trade-offs

- **Two mechanisms**: derived through the asset (ADR-016) and frozen copies (here). The column name says which:
  `marking_ids` (live ids), `marking_levels` (frozen levels), anything else (engine state, never filtered).
- **Every writer must stamp**, and the lowering must reach every copy: guarded by tests, not by the schema.
- **Re-marking an asset does not reach a past run**, by design.
- **Deleting every definition of a type** leaves nothing to compare its levels with: those rows become visible.
- **The Findings menu is not covered**: `findings` still follows its location asset, so a finding found on a
  GREEN asset by a RED chain is visible there. Follow-up after the findings refactoring (#7848): issue #9978,
  proposal in the tech design.
- Lowering is re-propagated at most one pass per template; beyond, the higher marking stays (fail-closed).

### Neutral

- No REST contract change; nothing computed, stamped or filtered with `MARKING` off, even for a run marked
  while it was on.
- Rows written before this decision are unmarked: reset and relaunch the simulation.
- Elasticsearch reads stay unfiltered by marking (issue #3768).
