# ADR-027: Chained runs keep every incomparable marking path on the attack path

|  |  |
| --- | --- |
| Status | Proposed |
| Related | https://github.com/OpenAEV-Platform/openaev/issues/10577 |
| Amends | [ADR-026 — Chained runs freeze the propagated marking on the attack path](./ADR-026-chained-runs-freeze-the-propagated-marking-on-the-attack-path.md): "incomparable markings keep the stored one" |

## 1. Context

ADR-026 gives a value the least restrictive marking among its producers. When two producers' markings are
incomparable, it keeps the one stored first. Two markings are incomparable when neither is lower or equal on
every type: `TLP:RED` vs `PAP:PURPLE`, or `TLP:RED + PAP:GREEN` vs `TLP:GREEN + PAP:RED`.

Example: scan A (`TLP:RED`) finds port 443, then scan B (`PAP:PURPLE`) finds it too. The port keeps `TLP:RED`.
Step 2, which uses the port, and every step after it are hidden from a reader cleared for `PAP:PURPLE` only,
although that reader could reach step 2 through scan B. If B runs first, the port keeps `PAP:PURPLE` and the
`TLP:RED`-only reader loses the chain instead: the result depends on the order of execution, against ADR-026's
driver 4.

Terms used below:

- A **lineage** of a row is one chain of producers that leads to it (scan A → step 2, or scan B → step 2).
- A **path** is the set of markings along one lineage, all required to see the row, e.g. `{TLP:RED, PAP:GREEN}`.
- A reader **covers** a path when their clearance includes every marking in it: markings within a path are
  required together (AND), paths are alternatives (OR).
  - `[{TLP:RED}, {PAP:PURPLE}]` is visible to a reader cleared for `TLP:RED` or `PAP:PURPLE`.
  - `[{TLP:RED, PAP:PURPLE}]` is visible only to a reader cleared for both `TLP:RED` and `PAP:PURPLE`.

## 2. Decision drivers

1. **No leak through lineage** (ADR-026): a row stays hidden from a reader who covers none of its lineages.
2. **No over-hiding**: a reader who covers one complete lineage sees the row.
3. **Same result whatever the order of execution.**
4. **Read cost bounded per row**: one own-column predicate, no walk of the run's history.
5. **Snapshot** (ADR-026): what a run did, and who may see it, is fixed when it runs.

## 3. Considered options

### Option A: keep the stored marking (ADR-026, do nothing)

**Pros**: no change.<br/>
**Cons**: hides a whole chain from readers entitled to it, depending on the order of execution (drivers 2, 3).

### Option B: keep every incomparable path, in the engine and on the attack path rows

A row's marking becomes a list of paths; it is visible when the reader covers at least one. The engine keeps
the paths of each value and computes those of each step; the attack path rows freeze them.

**Pros**: meets all five drivers (no leak, no over-hiding, order-independent, one predicate per row, snapshot);
the paths are computed where ADR-026 already computes the marking, the only place that sees a value found again.<br/>
**Cons**: the number of paths of a step is the product of those of the values it consumes; the engine, its state
and the attack path rows change format.

### Option C: keep the engine, compute the paths when writing the attack path

The attack path writer looks for every producer of each consumed value and combines their markings.

**Pros**: the engine state keeps its format.<br/>
**Cons**: a second lineage computation, outside the engine, to keep aligned with it; the engine must still signal
a value found again under an incomparable marking, which it ignores today.

### Option D: lower to a single marking when it gives the same readers

Rejected: only works when one path covers the others' readers, never across types.

## 4. Decision

We choose **Option B**: the only option that shows a row to every reader of one of its lineages (driver 2), in any
order (driver 3), with one predicate per row (driver 4).

- **The rule.** `paths(value)` = the minimal paths among its producers. `paths(step)` = every combination of one
  path per consumed value, joined with the markings of its target and of the filters that open it. Within a path,
  one marking per type is kept (the highest); a path that another one makes redundant (lower or equal on every
  type) is removed. No cap: removing any other path would hide a row from entitled readers.
  Example: a step uses the port (`[{TLP:RED}, {PAP:PURPLE}]`) and a credential (`[{TLP:AMBER}]`) on a
  `TLP:GREEN` target. Its paths are `{TLP:RED}` (RED + AMBER + GREEN, highest TLP kept) and
  `{PAP:PURPLE, TLP:AMBER}`.
- **A value found again** with a path lower than a stored one replaces it (ADR-026's lowering); with an
  incomparable one, adds it; with a higher one, changes nothing. The new paths reach every step that consumed the
  value and their attack path rows, in one transaction. The marking stays out of the execution hash: nothing runs
  twice.
- **Storage.** `attackpath_execution.marking_levels`, `attackpath_finding.marking_levels` and
  `workflow_state_entries.chaining_marking_ids` become JSON lists of paths; `step_data._chaining_markings` holds
  a list of paths, and a flat list of ids is refused as unreadable. `NULL` stays unmarked; an empty list is never
  written. Each column is dropped and added again as `jsonb` (nullable, no default): catalog-only changes, no
  rewrite. The MARKING feature is in development and no customer has used it, so no value is converted.
- **Read.** Visible when one path is contained in the levels the clearance covers, computed once per statement as
  today; the slow fallback stays per path. JSON was measured against a child table with one row per path
  (100 000 rows, 1 to 27 paths): reading one simulation went from about 3 ms today to 9 to 15 ms in JSON and
  about 165 ms with the table, whose path lookups the automatically added predicate cannot tune per query.
- **Execution is unchanged**: the launcher still covers every marking of the target asset (ADR-009).

## 5. Consequences

### Positive

- A reader sees the part of a chain they are entitled to through any of its lineages, whatever the order of
  execution.
- A row with a single path, or values found again under comparable markings, reads and lowers as today.

### Negative / trade-offs

- The paths of a step multiply with the values it consumes; most rows keep a single path, but the worst case
  grows with the chain.
- The filter costs 3 to 5 times today's on the attack path, a few milliseconds per page.
- The columns are dropped and added again: the rows that held a marking under the former `text[]` format are
  unmarked after the migration, and simulations run with `MARKING` on must be relaunched. A node of the previous
  release fails on these columns until it is upgraded (an error, never a wrong marking).

### Neutral

- Only rows written since the attack path marking (3.261210.0) with `MARKING` on hold a value; every other row is
  `NULL` and stays unmarked, and nothing is converted. Step data written with a flat list of ids is refused, not
  read.
- No REST contract change; the Findings menu is still not covered (ADR-026, issue #9978).
- Nothing changes with `MARKING` off.
