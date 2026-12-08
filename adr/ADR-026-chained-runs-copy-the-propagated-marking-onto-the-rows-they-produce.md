# ADR-026: Chained runs copy the propagated marking onto the rows they produce

|  |  |
| --- | --- |
| Status | Proposed |
| Related | https://github.com/OpenAEV-Platform/openaev/issues/8555 |
| Design docs | [`brainstorming/marking/task4/issue-8555-chained-and-autonomous-clearance.md`](../brainstorming/marking/task4/issue-8555-chained-and-autonomous-clearance.md) (sections 8 and 9) |
| Builds on | [ADR-006 — Workflow scope rule execution snapshot](./ADR-006-workflow-scope-rule-execution-snapshot.md), [ADR-009 — Marking-based access control](./ADR-009-marking-based-access-control.md), [ADR-016 — Marking side effects on related entities](./ADR-016-marking-side-effects-on-related-entities.md), [ADR-025 — Marking on chaining's stored asset references](./ADR-025-marking-on-chaining-stored-asset-references.md) |
| Amends | ADR-016 (Variant A rejected) and ADR-025 (Option C rejected), for the rows a chained run produces |

## 1. Context

ADR-016 filters the data derived from a marked asset **through the asset**: no `marking_ids` on derived
tables, a predicate per hop declared in `MarkingDerivedTables` (`linkedTo`, `throughLinkRows`). It rejected
copying the marking (Variant A): "a marking copied by application code is a marking someone will forget to
copy". ADR-025 kept that rule for chaining's scope rules (Option C).

Both cover data that comes from **one** asset, one or two hops away. A chained run breaks that assumption.
A step exists only because of the data it consumed: a scan on a `TLP:RED` server discovers `10.0.0.5`, and a
later step on a `TLP:GREEN` machine targets that IP. That step, and what it finds, reveal what the RED scan
found, so a GREEN reader must not see them, although every asset they touch is GREEN. Their visibility
depends on their **lineage**: every value consumed, by every ancestor step, back to the first one. The same
value can be produced by several steps (a GREEN and a RED scan both find `10.0.0.5`), and it is then as
visible as its least restricted producer.

Chained runs are also **snapshots** (ADR-006): what a run did and whom it was shown to is fixed when it
runs. Re-marking an asset afterwards must not rewrite the visibility of a past attack path.

## 2. Decision drivers

In priority order:

1. **No leak through lineage**: a row produced from restricted data is hidden, even on a visible asset.
2. **Snapshot of a chained run**: its visibility does not move when an asset is re-marked later.
3. **Read cost bounded per row**: the attack path graph and its delta polling read thousands of rows; the
   filter must not walk the run's history on every read.
4. **Correctness does not depend on the order of execution**: RED producer first or GREEN first, same end
   state.
5. **ADR-016 stays the rule everywhere else**: the exception is limited to what a chained run produces.

## 3. Considered options

### Option A: derive at read from stored asset references (ADR-016 Variant B, extended)

The engine carries source asset ids instead of markings; link tables record which assets each attack path
row comes from; a new shape "visible only if every source is visible" is added to `MarkedTable`.

**Pros**: the asset stays the only place a marking is stored; re-marking is live.
**Cons**: lineage is transitive and recursive, which a per-hop SQL predicate cannot express: each row needs
its full ancestry flattened into link rows, or a recursive walk on every read (driver 3). "As visible as
its least restricted producer" needs at-least-one-path semantics per value, a heavier schema and query.
Re-marking an asset rewrites past runs (driver 2). A deleted source asset has no answer that is both safe
and visible.

### Option B: propagate a copy along the chain, stamp it on the produced rows

The engine computes the marking of each step when it creates it: the union of the markings of the values it
consumed, of its target, and of the lowest level of values that opens its filters. Each value it produces
keeps the least restrictive marking among its producers. The attack path rows the step writes get that
marking in their own `marking_ids` column, filtered by the inspector like `assets`.

**Pros**: one indexable predicate per row, the same as `assets` (driver 3); the marking is fixed at run time
(driver 2); computed once, in the engine that already knows the lineage. Lowering only (when a less
restricted producer finds the same value) makes the end state independent of the order (driver 4).
**Cons**: the copy must be written by each write path of those tables, and lowered when a value is found
again; it goes stale on purpose when an asset is re-marked.

### Option C: hide the whole simulation as soon as one step touches restricted data

ADR-016's Option 2. Rejected: one RED scan would hide the whole run, including what a GREEN reader is
cleared for.

### Option D: do nothing

Rejected: a GREEN reader sees the steps and findings of a RED chain (driver 1).

## 4. Decision

We choose **Option B**, because it is the only option that hides by lineage (driver 1) while keeping a
chained run a snapshot (driver 2) and the read cost of one own-column predicate (driver 3).

Concretely:

- **Two kinds of columns, never mixed.**
  - *Filtered copies*, named `marking_ids` and listed in `openaev.marking.active-tables`: the rows a reader
    sees (`attackpath_execution`, `attackpath_finding`).
  - *Engine provenance*, **not** named `marking_ids` and never filtered: the marking of each value in the
    workflow state, and of each step in its data (`_chaining_markings`). Filtering them would make the
    engine silently drop values it must see. Their name keeps them out of the inspector:
    `MarkedTables.restrictTo` refuses a table without a `marking_ids` column.
- **Stamped once, only lowered.** A row is written with its marking (fail closed: a step whose marking
  cannot be computed is not created). A later, less restricted producer lowers the steps that consumed the
  value, and their rows, without running them again: the marking is out of the execution hash.
- **Snapshot.** Re-marking an asset does not change the rows of a past run.
- **Scope of the exception.** Only rows produced by chained execution. Classic simulations and everything
  else stay derived through the asset (ADR-016).
- **Findings menu** (follow-up, after the findings refactoring #7848): the same rule. Each occurrence
  copies `marking(location asset) ∪ marking(chained step)` (empty for a time-based inject), and a finding
  takes the least restrictive marking of its occurrences. Re-marking the location asset re-stamps its
  occurrences from their stored provenance, so the Findings menu, a cross-simulation inventory, keeps
  following the asset as it does today.
- **Deleted marking definitions.** The existing cleanup removes the id from every `marking_ids` column;
  stamping drops ids that have no definition left, so a run in progress cannot write one back.
- **Feature flag.** With `MARKING` off, nothing is propagated or stamped.

## 5. Consequences

### Positive

- A row produced from restricted data is hidden from a reader not cleared for it, whatever asset it ran
  on.
- Reading the attack path costs the same as reading assets; no recursion at read time.
- A chained run is shown the same way today and in a year: its visibility is part of the snapshot.
- The order in which producers run does not change the result.

### Negative / trade-offs

- **Two mechanisms**: derived through the asset (ADR-016) for most tables, copied for chained output. Each
  table uses exactly one, and its name and registry say which.
- **Every write path must stamp**, and the lowering must reach every copy (steps, values, executions,
  findings). A missed path writes an unmarked row: covered by tests per path, not by the schema.
- **Re-marking an asset does not reach past chained runs**, by design. A reader cleared later still does
  not see a run that was RED.
- **Write cost**: the workflow state upserts and the lowering lock rows while a run is in progress.
- **Elasticsearch-served reads** stay unfiltered by marking (pre-existing gap, issue #3768).

### Neutral

- No REST contract change: the filtering stays below the endpoints.
- Rows written before this decision are unmarked; resetting and relaunching the simulation stamps them.
