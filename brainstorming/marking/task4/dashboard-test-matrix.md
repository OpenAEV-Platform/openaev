# Task 4 — Dashboards: marking, RBAC and grant test matrix (step 12)

**Goal.** Check, through the real pipeline (agent → findings → indexing → dashboard), that a dashboard
shows each reader what the REST API and the UI show them: no more, no less. Three dimensions:

- **Marking**: a reader never sees an asset above their clearance, nor anything held only through it.
- **RBAC**: a reader without the capability of an indexed type sees none of its documents.
- **Grant**: a reader without `ACCESS_ASSESSMENT` sees only the scenarios and simulations granted to
  them, and what their runs produced.

The rules are already covered by API integration tests (plan §3). This matrix adds what they cannot
see: real runs, real findings and vulnerable endpoints, the custom dashboard and its widgets, and the
Statistics tab.

## 1) Fixture

### Assets

Three endpoints, each a fake agent (`FakeAgentApiHelpers.register`), so injects dispatch to them and
their callbacks produce findings.

| Asset | Name in the product | Marking |
|---|---|---|
| `A-RED` | `dash-red-manual` | `TLP:RED` |
| `A-GREEN` | `dash-green-manual` | `TLP:GREEN` |
| `A-NONE` | `dash-none-manual` | none |

Plus one **asset group** `G-ALL` = `dash-group-manual`, holding the three assets, targeted by one inject
(`I-GROUP`, below) so the dashboard holds an asset group expectation row (step 16, #10687).

Names end with the seed's suffix: `manual` for the seed, the test's own suffix in a Playwright run.

### Readers

Two clearances, `TLP:RED` and `TLP:GREEN`. RBAC and grants are per group, so each rights profile is its
own user. Groups and roles are created by the test, not taken from the seeded `Manager` / `Observer`,
so the result does not depend on the seed.

| User (login / password) | Clearance | Capabilities | Grants | Used in |
|---|---|---|---|---|
| `red`<br>`e2e-dash-red@openaev.io` / `e2e-dash-red` | `TLP:RED` | full read: `ACCESS_DASHBOARDS`, `ACCESS_ASSETS`, `ACCESS_FINDINGS`, `ACCESS_ASSESSMENT` | none (bypass) | Marking |
| `green`<br>`e2e-dash-green@openaev.io` / `e2e-dash-green` | `TLP:GREEN` | full read | none (bypass) | Marking |
| `green-no-findings`<br>`e2e-dash-green-no-findings@openaev.io` / `e2e-dash-green-no-findings` | `TLP:GREEN` | full read minus `ACCESS_FINDINGS` | none | RBAC |
| `green-no-assets`<br>`e2e-dash-green-no-assets@openaev.io` / `e2e-dash-green-no-assets` | `TLP:GREEN` | full read minus `ACCESS_ASSETS` | none | RBAC |
| `green-granted`<br>`e2e-dash-green-granted@openaev.io` / `e2e-dash-green-granted` | `TLP:GREEN` | `ACCESS_DASHBOARDS`, `ACCESS_ASSETS`, `ACCESS_FINDINGS`, no `ACCESS_ASSESSMENT` | OBSERVER on `S1` (before launch), on `S2` (after launch) | Grant |
| `red-granted`<br>`e2e-dash-red-granted@openaev.io` / `e2e-dash-red-granted` | `TLP:RED` | same as `green-granted` | same | Grant × Marking |

### Runs

Three scenarios, each launched once. A launch creates a simulation with **the same name as its scenario**,
so `Dash S1 manual` is both the scenario `S1` and its simulation `SIM1`.

| Scenario | Simulation | Grant to the `*-granted` group |
|---|---|---|
| `S1` = `Dash S1 manual` | `SIM1` = `Dash S1 manual` | on `S1`, **before** launch: `SIM1` gets a copy |
| `S2` = `Dash S2 manual` | `SIM2` = `Dash S2 manual` | on `S2`, **after** launch: `SIM2` not granted (7a) |
| `S3` = `Dash S3 manual` | `SIM3` = `Dash S3 manual` | none: `SIM3` not granted |

Each inject is titled `Dash <scenario> <inject> manual`: `Dash S1 all manual` is the inject `I-ALL` of
`S1`. The scenario holds the template, its simulation a copy with the same title; the dashboard counts the
copies only (see below). All injects use the same CVE payload (§3.2). The 10 injects of the runs:

| Scenario | Inject (`I-…`) | Title in the product | Targets | Expectation rows | CVE reported |
|---|---|---|---|---|---|
| `S1` | `I-ALL` | `Dash S1 all manual` | `dash-red-manual`, `dash-green-manual`, `dash-none-manual` | 3 (one per asset) | `CVE-2026-1010` on red, `CVE-2026-1011` on green, `CVE-2026-1012` on none |
| `S1` | `I-RED` | `Dash S1 red manual` | `dash-red-manual` | 1 | `CVE-2026-1010` |
| `S1` | `I-GREEN` | `Dash S1 green manual` | `dash-green-manual` | 1 | `CVE-2026-1011` |
| `S1` | `I-NONE` | `Dash S1 none manual` | `dash-none-manual` | 1 | `CVE-2026-1012` |
| `S1` | `I-GROUP` | `Dash S1 group manual` | the asset group `dash-group-manual` (its three assets run it) | 4 on the dashboard: one per asset, plus one for the group (7 in the database, see [M19 and M20 in detail](#m19-and-m20-in-detail)) | `CVE-2026-1010` on red only; green and none report no CVE |
| `S2` | `I-ALL` | `Dash S2 all manual` | `dash-red-manual`, `dash-green-manual`, `dash-none-manual` | 3 (one per asset) | `CVE-2026-1020` on red, `CVE-2026-1021` on green, `CVE-2026-1022` on none |
| `S2` | `I-RED` | `Dash S2 red manual` | `dash-red-manual` | 1 | `CVE-2026-1020` |
| `S2` | `I-GREEN` | `Dash S2 green manual` | `dash-green-manual` | 1 | `CVE-2026-1021` |
| `S2` | `I-NONE` | `Dash S2 none manual` | `dash-none-manual` | 1 | `CVE-2026-1022` |
| `S3` | `I-GREEN` | `Dash S3 green manual` | `dash-green-manual` | 1 | `CVE-2026-1031` |

So the scenario targets are the union of its injects' targets: `S1` and `S2` target the three assets,
`S3` only `dash-green-manual`. In a run, `I-ALL` and the single-asset inject report the same CVE on the
same asset: one finding, one vulnerable endpoint per asset and simulation.

`I-GROUP` targets the group, not the assets: it is indexed with `base_asset_groups_side` = the group and
no `base_assets_side`, so it adds no bar to the "by asset" breakdowns. Its expectations:

| Row | Admin and `red` | Why |
|---|---|---|
| `dash-red-manual` | `FAILED`, 0 | red reports `CVE-2026-1010`: vulnerable |
| `dash-green-manual` | `SUCCESS`, 100 | no CVE: "Not vulnerable" |
| `dash-none-manual` | `SUCCESS`, 100 | no CVE: "Not vulnerable" |
| the group (`base_asset_side` empty) | `FAILED`, 0 | stored verdict over **every** asset of the group, red included |

A `green` reader sees the green and none rows (two successes) under a failed group: the group's result
comes from the red asset they cannot see. That is the leak of step 16 (M20). Red is the only asset that
fails on purpose: if it succeeded and the others failed, the group would fail with or without red and the
row could not show the leak.

Each agent reports one CVE **per run and asset** (`cveOf` in `utils/dashboardMatrix.ts`, e.g. `S1` /
`A-RED` → `CVE-2026-1010`). A finding exists per type, value and location (#7848): with one CVE per asset
for every run, `CVE-RED` would be one finding with occurrences in `SIM1`, `SIM2` and `SIM3`, and the
grant rows would depend on the open question of step 19. With one CVE per run, each finding belongs to
one simulation. Admin totals once indexed: 10 injects, 17 expectations, 7 findings, 7 vulnerable
endpoints.

### Dashboard "Matrix &lt;suffix&gt;"

**How it is built.** The seed creates one custom dashboard as admin, through the API
(`buildFixture` in `tests_e2e/utils/dashboardMatrix.ts`), the same widgets a user could build in the UI.
Readers only open it: **every reader sees the same widgets with the same configuration, and the server
applies the reader's scope (clearance, capabilities, grants) when it computes each widget**. So the
difference between two readers on one widget is exactly what the reader scope hides.

Every widget:

- reads one index, picked by a filter `base_entity` = the entity;
- is narrowed to **the fixture's own documents** (second filter, table below), so data left by other
  tests or by your own work never counts;
- covers all time (`time_range` `ALL_TIME` on `base_created_at`): nothing drops out because of its date;
- names its series `''`, as the UI does (a bar chart with an unnamed series draws an empty box).

For each entity there are up to three widgets, laid out three per row in this order:

| Widget (title) | UI type | What it measures | Call it makes (DevTools) |
|---|---|---|---|
| `<entity> list` | List | **which** documents the reader gets, by name (no asset column: a list cannot render asset ids) | `POST …/dashboards/entities/<widget id>` |
| `<entity> number` | Number | **how many** documents the reader gets | `POST …/dashboards/count/<widget id>` |
| `<entity> by asset` | Vertical bar chart, mode *structural* (one bar per value of a field) | **how many documents per asset**, one bar per asset the documents reference; a hidden asset must have no bar | `POST …/dashboards/series/<widget id>` |

The second filter and the asset field of the breakdown, per entity:

| Entity (index) | Narrowed to | Breakdown field (`<entity> by asset`) | List columns | Matrix rows |
|---|---|---|---|---|
| Asset (`asset`) | `base_id` in the three asset ids | — (an asset is its own bar) | name | M1, M2, R1 |
| Scenario (`scenario`) | `base_id` in `S1`, `S2`, `S3` | `base_assets_side` (the scenario's targets) | name | M3–M5, G1 |
| Simulation (`simulation`) | `base_id` in `SIM1`, `SIM2`, `SIM3` | `base_assets_side` | name | M7, G2 |
| Inject (`inject`) | `base_simulation_side` in `SIM1`, `SIM2`, `SIM3` | `base_assets_side` (the inject's targets) | title, status | M8–M10, G3 |
| Inject expectation (`expectation-inject`) | `base_simulation_side` in `SIM1`, `SIM2`, `SIM3` | `base_asset_side` (the one asset of the row; a group row has none, so no bar) | inject title, type, status, score | M11, M12, G4, R4 |
| Finding (`finding`) | `base_simulation_side` in `SIM1`, `SIM2`, `SIM3` | `base_endpoint_side` (the asset it was found on) | CVE, type | M13, M14, R5 |
| Vulnerable endpoint (`vulnerable-endpoint`) | `base_simulation_side` in `SIM1`, `SIM2`, `SIM3` | `vulnerable_endpoint_id` (the asset itself) | hostname, findings summary | M15, M16, R6 |

The run documents (injects, expectations, findings, vulnerable endpoints) are narrowed by simulation, not
by scenario: a scenario also holds its own template injects, which are not run, and they stay out. Every
count is about what the runs produced.

Plus one widget for the hidden-asset filter (7b), **"scenarios targeting the red asset"**: a Number on the
scenarios, narrowed like the scenario widgets, with a third filter `base_assets_side` = the id of
`dash-red-manual`. It measures whether a reader can learn, by filtering, which documents point at an
asset they cannot see: it must count 0 for a reader without `TLP:RED` (M6).

And one List for the asset group (step 16), **"asset group expectations"**: the expectations narrowed like
the expectation widgets, with a third filter `base_asset_group_side` = the id of `dash-group-manual`, and the
columns inject title, asset, asset group, status and score. It holds the rows of `I-GROUP`: one per asset
and one for the group itself (M19, M20). The asset and group columns show raw ids, not names; the group
row has an empty asset.

## 2) Matrix

**Every cell is the expected result**: what the reader should see if the product is right, not what it
does today. `✅` = the reader sees it, `❌` = the reader must not see it (not listed, not counted, no
bar). Where today differs on purpose (a known gap), the cell says "today … / expected …".

The manual pass (§3.6 step 5) records what it saw in the **Seen** column of each table: `OK` when it
matches, otherwise what showed instead. An empty cell is not checked yet.

Values cover **the whole fixture** (`S1`, `S2`, `S3`), as the widgets do. Asset names are short for
`dash-<red|green|none>-manual`; CVEs are `CVE-2026-1` + run + asset (`S1` red = `1010`, green = `1011`,
none = `1012`; `S2` = `102x`; `S3` green = `1031`). A breakdown is written `asset: bar height`. A list widget shows names only (no asset column: the
list has no renderer for asset ids); the targets a reader gets are checked on the breakdowns (names on the
bars) and, for M4 and M9, in the widget's API response (asset ids, compare with §1's ids printed by the seed).

What the fixture holds (admin view): 3 scenarios, 3 simulations, 10 injects (5 in `SIM1`, 4 in `SIM2`, 1 in
`SIM3`), 17 expectations, 7 findings, 7 vulnerable endpoints, 3 assets, 1 asset group.

### 2.1 Marking (`red` vs `green`, full read)

| # | Entity / widget | `red` | `green` | Rule | Seen |
|---|---|---|---|---|---|
| M1 | Asset list | `red`, `green`, `none` | `green`, `none` | An asset is hidden above the clearance; unmarked is visible to all | ✅ ok |
| M2 | Asset number | 3 | 2 | Same | ✅ ok |
| M3 | Scenario list / number | `S1`, `S2`, `S3`; 3 | `S1`, `S2`, `S3`; 3 | A scenario is not hidden by its targets | ✅ ok |
| M4 | Scenario targets in the returned documents (`base_assets_side`): DevTools, response of `POST …/dashboards/entities/<scenario list widget>` | `Dash S1 manual`: `red`, `green`, `none` ids<br>`Dash S2 manual`: `red`, `green`, `none` ids<br>`Dash S3 manual`: `green` id | `Dash S1 manual`: `green`, `none` ids (2, no `red`)<br>`Dash S2 manual`: `green`, `none` ids (2, no `red`)<br>`Dash S3 manual`: `green` id | Hidden ids stripped (step 5) | ✅ ok |
| M5 | Scenario breakdown by asset | `red`: 2, `green`: 3, `none`: 2 | `green`: 3, `none`: 2; no `red` bar | Bucket `exclude` (step 5) | ✅ ok |
| M6 | Scenarios targeting `red` (filter widget) | 2 (`S1`, `S2`) | 0 | Filter sees visible targets only (7b) | ✅ ok |
| M7 | Simulation list / number / breakdown by asset | `SIM1`, `SIM2`, `SIM3`; 3; `red`: 2, `green`: 3, `none`: 2 | `SIM1`, `SIM2`, `SIM3`; 3; `green`: 3, `none`: 2 | As M3–M5 | ✅ ok |
| M8 | Inject list / number | 10: `all`, `red`, `green`, `none` of `S1` and `S2`, `group` of `S1`, `green` of `S3` | 10, same injects | An inject is not hidden by its targets (as the REST list) ⚠️ | ❌ [#10688](https://github.com/OpenAEV-Platform/openaev/issues/10688): 9 for both (before `I-GROUP`), but the status column shows the stored status (`EXECUTED` on `Dash S1 red manual` for `green`, `NOT_VISIBLE` on the inject page) |
| M9 | Inject targets in the returned documents: DevTools, response of `POST …/dashboards/entities/<inject list widget>` | `all`: 3 assets; `red`: `red`; `group`: no asset, `base_asset_groups_side` = the group | `all`: `green`, `none`; `red`: none; `group`: same as `red` reader | Stripped; the `red` inject listed with no target (as `S3` in 7b) |  |
| M10 | Inject breakdown by asset | `red`: 4, `green`: 5, `none`: 4 | `green`: 5, `none`: 4 | Bucket `exclude`; `I-GROUP` has no asset target, so no bar | ✅ ok |
| M11 | Expectation list / number | 17 | 12: none on `red` (the group row stays) | A row is hidden with its asset (`base_asset_side`) | ✅ ok |
| M12 | Expectation breakdown by asset | `red`: 5, `green`: 6, `none`: 5 | `green`: 6, `none`: 5 | Same; the group row has no asset, so no bar | ✅ ok |
| M13 | Finding list | `1010`, `1011`, `1012`, `1020`, `1021`, `1022`, `1031` | `1011`, `1012`, `1021`, `1022`, `1031` | A finding is hidden with its endpoint | ✅ ok |
| M14 | Finding number / breakdown by asset | 7; `red`: 2, `green`: 3, `none`: 2 | 5; `green`: 3, `none`: 2 | Same | ✅ ok |
| M15 | Vulnerable endpoint list (hostname) | `red` ×2, `green` ×3, `none` ×2 | `green` ×3, `none` ×2 | Hidden with `vulnerable_endpoint_id`; one row per endpoint and run |  |
| M16 | Vulnerable endpoint number | 7 | 5 | Same |  |
| M17 | `SIM1` Statistics tab, with the matrix dashboard selected | as on the custom dashboard | as on the custom dashboard | One rule for every dashboard (§4.5): the tab does not widen it |  |
| M18 | Re-marking: admin marks `none` `TLP:RED`, readers refresh | unchanged | assets 1, expectations 7, findings 3, vulnerable endpoints 3: `none` and its data gone | The scope is resolved on every call, no cache |  |
| M19 | "asset group expectations" list, read on the dashboard (no click: a row opens the inject page, the same for every row): count the rows, read the asset column; see [M19 and M20 in detail](#m19-and-m20-in-detail) | 4 rows: red `FAILED` 0, green `SUCCESS` 100, none `SUCCESS` 100, group `FAILED` 0 | 3 rows: green `SUCCESS` 100, none `SUCCESS` 100, group; no red row | A row is hidden with its asset, also under a group | ✅ ok |
| M20 | Same list: the **group** row's status and score | `FAILED`, 0 | expected: depends on the option of step 16, no group row (option 1) or `SUCCESS` 100 recomputed from the visible assets, as on the inject page (option 4); today the stored `FAILED` 0 | The group verdict follows what the reader sees (step 16) | ❌ [#10687](https://github.com/OpenAEV-Platform/openaev/issues/10687): today `FAILED` 0 for `green`, while the inject page shows this reader the group "Not vulnerable", 100 (both seen on screen 2026-12-21) |

#### M19 and M20 in detail

The four rows are one inject (`Dash S1 group manual`) aimed at one group (`dash-group-manual`), which
holds the three assets. That gives one row per asset plus one row for the group as a whole. The list
shows the asset and group columns as raw ids: match them with the ids printed by the seed (fixture
summary); the group row is the one with an empty asset.

| asset column | Which row | status / score | `red` sees it | `green` sees it |
|---|---|---|---|---|
| id of `dash-red-manual` | red asset (reported a CVE) | 🔴 `FAILED` 0 | yes | no (hidden by marking) |
| id of `dash-green-manual` | green asset | 🟢 `SUCCESS` 100 | yes | yes |
| id of `dash-none-manual` | none asset | 🟢 `SUCCESS` 100 | yes | yes |
| *(empty)* | the group | 🔴 `FAILED` 0 | yes | yes |

- **M19**: `red` sees 4 rows, `green` sees 3, without the red asset's row.
- **M20**: for `green`, the group row is still `FAILED` 0, although both assets it sees succeeded (step
  16, [#10687](https://github.com/OpenAEV-Platform/openaev/issues/10687)). The inject page already shows
  this reader the group `SUCCESS` 100, recomputed from the visible assets (#10382). What the dashboard
  should show depends on the option step 16 takes: no group row (option 1), or `SUCCESS` 100 like the
  inject page (option 4).

Why four rows: a group-targeted inject creates its expectations on three levels, agent → asset → group
(`AbstractTechnicalBehavior`). The database holds 7 rows for this inject: 3 agent rows (the leaves,
where the result is recorded), 3 asset rows (from their agents) and 1 group row (from all its assets,
`FAILED` as soon as one fails). The dashboard indexes only the rows without an agent
(`InjectExpectationRepository.findForIndexing`, `agent_id IS NULL`), hence 4. The group verdict is
computed once over every asset and stored: hiding the red row does not take the red failure out of it.

A click on a row opens the inject page (`?expectation_id=` only scrolls to the expectation type), the
same page for the four rows: do not click to check M19 or M20.

⚠️ M8: the `red` inject has only a hidden target. The REST list shows such an inject (status `NOT_VISIBLE`,
ADR-024), so the dashboard does too. To confirm with Soumaya if the product wants it hidden instead.

**Known gaps** (assert the current behaviour, linked to the step, so the test flips when the step lands):
- Execution status of the `all` inject for `green` (step 17): the stored status, not the visible one.
- Execution status of the `red` injects for `green` (step 17, #10688), **seen 2026-12-21**: the inject list shows
  `EXECUTED` for `Dash S1 red manual`, while the inject page shows `NOT_VISIBLE` to the same reader.
- Expectation score of an asset group row (step 16, [#10687](https://github.com/OpenAEV-Platform/openaev/issues/10687)): M20, the group row keeps the stored verdict.
- Asset labels in breakdowns (step 14, [#10685](https://github.com/OpenAEV-Platform/openaev/issues/10685)): R3, a reader without `ACCESS_ASSETS` sees
  "deleted" instead of the asset name.
- Ids carried by an asset (step 13, [#10684](https://github.com/OpenAEV-Platform/openaev/issues/10684)): G9, a granted reader gets
  the ids of simulations, scenarios and findings it cannot open.
- "vulnerable-endpoint by asset" draws no bar for any reader, admin included (measured 2026-12-21): the
  breakdown on `vulnerable_endpoint_id` returns no bucket. No row relies on it (M15, M16 use the list and the
  number); to investigate before a Playwright test uses it.

### 2.2 RBAC (one capability removed, `green` clearance)

| # | Entity / widget | `green-no-findings` | `green-no-assets` | Seen |
|---|---|---|---|---|
| R1 | Asset list / number | as M1, M2 (`green`, `none`) | ❌ empty / 0 |  |
| R2 | Scenario / simulation / inject list | as M3, M7, M8 | as M3, M7, M8 |  |
| R3 | Scenario breakdown by asset | as M5 | `green`: 3, `none`: 2, labelled with the asset names; today "deleted" (step 14, known gap) | ❌ [#10685](https://github.com/OpenAEV-Platform/openaev/issues/10685): seen on screen 2026-12-21 as `green-no-assets`: one "deleted" position for the two assets. The API sends two buckets (3 and 2), both labelled "deleted", and the chart merges them by label |
| R4 | Expectation list / number | as M11 (12) | as M11 (12) |  |
| R5 | Finding list / number | ❌ empty / 0 | as M13, M14 (5) |  |
| R6 | Vulnerable endpoint list / number | ❌ empty / 0 (needs `ACCESS_FINDINGS`) | ❌ empty / 0 (needs `ACCESS_ASSETS`) |  |

### 2.3 Grants (no `ACCESS_ASSESSMENT`)

| # | Entity / widget | `green-granted` | `red-granted` | Rule | Seen |
|---|---|---|---|---|---|
| G1 | Scenario list / number | `S1`, `S2` (not `S3`); 2 | `S1`, `S2`; 2 | A scenario is read through its own grant |  |
| G2 | Simulation list / number | `SIM1` only; 1 | `SIM1` only; 1 | `SIM1` got a copy of the `S1` grant at launch; `SIM2` was launched before `S2` was granted (7a) |  |
| G3 | Inject list / number | the 5 of `SIM1` (`I-GROUP` included); none of `SIM2`, `SIM3` | same | A document follows its simulation, never its scenario |  |
| G4 | Expectation number | 7 (`SIM1`, no `red` row) | 10 (`SIM1`) | Grant **and** marking |  |
| G5 | Finding list | `1011`, `1012` | `1010`, `1011`, `1012` | Grant **and** marking |  |
| G6 | Vulnerable endpoint list | `green`, `none` (of `SIM1`) | `red`, `green`, `none` (of `SIM1`) | Same |  |
| G7 | Asset list | `green`, `none` | `red`, `green`, `none` | Assets are not grant-managed |  |
| G8 | Admin revokes the `SIM1` grant, `S1` still granted; reader refreshes | `S1`, `S2` listed; `SIM1` and its injects, expectations, findings, vulnerable endpoints gone | same | The scenario grant never opens the simulation (7a) |  |
| G9 | Asset list: ids carried by each asset (DevTools, `entities` call of "asset list": `base_simulation_side`, `base_scenario_side`, `base_findings_side`) | `SIM1` only; `S1`, `S2`; only the findings of G5 | same, with `red` | An asset does not reveal the simulations, scenarios and findings the reader cannot open (step 13) | ❌ [#10684](https://github.com/OpenAEV-Platform/openaev/issues/10684): today `green` carries `SIM1`, `SIM2`, `SIM3`, `S3` and 3 finding ids; `none` carries `SIM2` (measured 2026-12-21) |

### 2.4 Chained run (`red` vs `green`, full read)

The dashboard filter does not know how a run was scheduled: a chained inject is indexed with the same
fields as a time-based one, so §2.1 to §2.3 hold for both and stay time-based (deterministic, one
scheduler tick). Two things only a chained run has:

- the **attack-path** widget, served by its own code (`EsAttackPathService`);
- **lineage** (ADR-026): a step on a GREEN asset that exists only through RED data is hidden from a GREEN
  reader by the REST API and the UI, not yet by the dashboard (step 18).

**Fixture.** Chained scenario `SC` (`ScenarioApiHelpers.createScenario(name, true)`), scope `A-RED`,
`A-GREEN`, launched by `red`, run `SIMC`:
- step 1, CVE scan on the scope: `A-RED` reports `CVE-RED`, `A-GREEN` reports `CVE-GREEN`;
- step 2, triggered by an event matching `CVE-RED`, runs on `A-GREEN` and reports `CVE-CHAIN`.

Dashboard: one **attack-path** widget on `SIMC`, plus the inject, expectation and finding lists of §1
filtered on `SC`.

| # | Entity / widget | `red` | `green` | Rule | Seen |
|---|---|---|---|---|---|
| CH1 | Attack-path widget | step 1 on `A-RED` and `A-GREEN`, step 2 | no `A-RED` node or bar | The widget goes through the reader filter |  |
| CH2 | Step 1 injects, expectations, findings | on both assets | on `A-GREEN` only | Asset marking, as §2.1 |  |
| CH3 | Step 2 inject, its expectation, `CVE-CHAIN` | ✅ | ✅ today, ❌ expected | Lineage, **known gap** (step 18): assert today's behaviour, naming the step |  |
| CH4 | `SIMC` in the REST API (inject list) as `green` | — | step 2 hidden | Reference value the dashboard must reach in step 18 |  |

## 3) Playwright implementation plan

Where: `openaev-front/tests_e2e/`, which CI already runs with Elasticsearch 9 and every preview feature
on (`MARKING` included). Template: `tests/simulation/simulation-marking-execution.spec.ts` (fake agents,
markings, launch, polling) and `tests/assets/assets-listing.spec.ts` (clearance cases).

### 3.1 New and changed files

| File | Change |
|---|---|
| `api-helpers/CustomDashboardApiHelpers.ts` | **New**: `createDashboard`, `addWidget` (`POST /api/custom-dashboards`, `…/{id}/widgets`), `count` / `series` / `entities` as the persona (`POST /api/dashboards/{count,series,entities}/{widgetId}`), `deleteDashboard` |
| `api-helpers/RoleApiHelpers.ts` | **New**: create a role with a given capability set, delete it |
| `api-helpers/GroupApiHelpers.ts` | Add `createGroup`, `setRoles` (`PUT /api/groups/{id}/roles`), `setMarkings` (`PUT /api/groups/{id}/markings`), `deleteGroup`; `addGrant` / `deleteGrant` exist |
| `api-helpers/PayloadApiHelpers.ts` | Add `createCvePayload`: a command payload with an output parser (§3.2) |
| `api-helpers/FakeAgentApiHelpers.ts` | `complete(agentId, injectId, status, message?)`: the message carries the CVE line |
| `api-helpers/ScenarioApiHelpers.ts` | Add `launch` (`POST /api/scenarios/{id}/exercise/running`), returns the simulation |
| `utils/dashboardMatrix.ts` | **New**: the fixture builder (§1), `buildFixture(request, suffix)` and `deleteFixture(request, suffix)`, and the expected values of §2 as data, so the spec loops over them |
| `tests/dashboards/dashboard-marking-matrix.spec.ts` | **New**: the spec (§3.3) |
| `tests/dashboards/dashboard-matrix.seed.spec.ts` | **New**: seeds the fixture for manual checks, kept in the database (§3.5) |

Every helper takes the `APIRequestContext` of the persona it acts as, as the existing ones do. Users
and groups are created by the spec, not by `auth.setup.ts`: they only serve this suite.

### 3.2 Producing findings without a real scanner

The agent callback runs the payload's output parsers on the trace message
(`AgentExecutionProcessingHandler` → `computeStructuredOutputFromOutputParsers`). So:

- the payload declares one parser: mode `STDOUT`, type `REGEX`, one element of type `cve`,
  `is_finding: true`, rule `(CVE-\d{4}-\d+) (\S+) (\S+)`, regex groups `id` → `$1`, `host` → `$2`,
  `severity` → `$3` (the fields `CVEOutputProcessor.validate` requires);
- each fake agent sends **two** traces:
  1. `execution_action: "command_execution"`, `execution_status: "SUCCESS"`, `execution_message:
     '{"stdout":"CVE-2026-<n> <hostname> high"}'`: the parsers only run on an execution trace with a
     success status, and read the `stdout` key of a JSON message;
  2. `execution_action: "complete"`, `execution_status: "EXECUTED"`: closes the inject.
- the CVE processor writes the finding on the agent's endpoint (no `asset_id` needed), and the
  vulnerable endpoint index follows.

**Spike result (2026-12-17, local, es9).** One fake agent, one inject in a simulation:
- finding `CVE` indexed with `base_endpoint_side` = the agent's endpoint, `base_inject_side`,
  `base_simulation_side` (sets, #7848 model);
- one vulnerable endpoint document **per endpoint and simulation** (`base_id` =
  `<asset id>_<simulation id>`), so the counts of §2 are per run;
- the payload's `VULNERABILITY` expectation is created on the asset and indexed (`FAILED`: the CVE was
  found);
- the finding is indexed about a minute after the callback: poll up to 120 s.

Script: `spike-cve.sh` (curl and jq, local token from `openaev-dev/.env`), to port into the helpers.

### 3.3 Spec structure

```
test.describe('Dashboards - marking, RBAC and grant matrix', () => {
  // serial: one fixture, built once, read by every persona
  beforeAll (as admin, ~3 min):
    1. markings ids; roles; groups with clearance + roles; users (§1 Readers)
    2. three fake agents, marked (replaceMarkings)
    3. CVE payload; S1, S2, S3 with their injects (§1 Runs)
    4. grant S1 → launch S1, S2, S3 → grant S2
    5. poll statuses until PENDING (InjectsExecutionJob, one tick per minute)
    6. each agent completes with its CVE line
    7. poll the admin count widgets until the indexed totals are reached
       (findings 3 per run, vulnerable endpoints 3 per run, expectations 6 per run), timeout ~120 s
    8. dashboard + widgets
  afterAll: delete dashboard, scenarios (cascade simulations), payload, agents' endpoints,
            grants, users, groups, roles

  describe('marking')  → for each row of §2.1, for red and green: API asserts on the widget
  describe('rbac')     → §2.2, for green-no-findings and green-no-assets
  describe('grant')    → §2.3, for green-granted and red-granted; G8 last (it revokes)
  describe('ui')       → per user: open the dashboard, the list widgets show the expected names,
                         the hidden ones have count 0; SIM1 Statistics tab gives the same (M17)
  describe('re-marking') → M18 last (it changes the fixture)
})

test.describe('Dashboards - chained run', () => {
  // its own fixture (§2.4): a chained run is slower and can fail on its own
  beforeAll: SC with its two steps, launch as red, drive the fake agents step by step,
             poll until step 2 is EXECUTED and CVE-CHAIN is indexed
  tests: CH1 to CH4
})
```

**API first, UI for a smoke.** Every cell of §2 is asserted through the dashboard endpoints, called with
the persona's own request context (`newRequestContextAs`): exact counts and bucket keys, fast, and no
locator to maintain. The UI part only opens the dashboard and the Statistics tab once per user and
checks the list widgets, like `assets-listing.spec.ts`: it proves the page goes through the same
filter, not every cell again.

**Waits.** Indexing is asynchronous (every 15 s): poll the admin's counts, never sleep. Absence checks
run after the presence checks of the same widget, so an empty answer means hidden, not "not indexed
yet".

**Run time.** About 4 to 5 minutes, dominated by the scheduler tick and indexing; within the 300 s test
budget only if the setup is in `beforeAll` (its own timeout: `test.setTimeout` in the hook, 240 s).

### 3.5 Seeding the fixture for manual checks

The manual checks and the spec read the same fixture, built by the same code: a second copy (a shell
script) would drift from what the spec checks. `fake-agent.sh` stays for driving one agent by hand.

`tests_e2e/tests/dashboards/dashboard-matrix.seed.spec.ts`, one test:
- skipped unless `SEED_DASHBOARD_MATRIX` is set, so the CI run (`yarn test:e2e` matches every spec)
  never seeds;
- `tests_e2e/.fixtures/dashboard-matrix-manual.json` (git-ignored) lists every id the last seed created,
  users included, saved after **each** creation, so a seed that failed or was stopped halfway is
  cleaned up too. A seed
  first deletes what the file lists (one object at a time: in parallel, a simulation was once left
  behind), then builds again: the database never holds two fixtures;
- the users keep the same emails and passwords from one seed to the next; only their ids change;
- no cleanup at the end, and none of the tests that change the data (G8, M18): the database holds the
  fixture of §1, and §2 reads as written;
- prints the user emails and passwords, the dashboard URL and the scenario and simulation ids.

```bash
cd openaev-front
# build (or rebuild) the fixture
SEED_DASHBOARD_MATRIX=1 yarn playwright test --project=setup --project=chromium tests_e2e/tests/dashboards/dashboard-matrix.seed.spec.ts
# delete it, users included, and build nothing
SEED_DASHBOARD_MATRIX=clean yarn playwright test --project=setup --project=chromium tests_e2e/tests/dashboards/dashboard-matrix.seed.spec.ts
```

In IntelliJ: the run configurations **Seed marking test data** and **Clean marking test data**
(`openaev-dev/*.run.xml`, next to *Frontend start*). They run the npm script `test:e2e` (which passes
`--project=setup --project=chromium`) on the seed spec, with `SEED_DASHBOARD_MATRIX=1` or `clean`. Not the
gutter icon on the spec: IntelliJ runs it with Vitest, which finds no test.

Then log in on `http://localhost:3001` as each user of §1 and go through §2 by hand. G8 and M18 are done
by hand last, as admin, since they change the fixture; run the seed again to reset it.

No wait for indexing once the seed has printed its summary: it polls until every run is indexed. A
marking or grant change (M18, G8) shows on the reader's next refresh: the reader filter is resolved from
Postgres on every call. To look at the raw documents (unfiltered, as admin sees them): Kibana Dev Tools
at `http://localhost:5601/app/dev_tools#/console`, or `http://localhost:9200/openaev_<entity>-000001/_search`.

The data stays in Postgres and Elasticsearch until the next seed. Locally:
- the backend runs with `application-dev.properties` (`openaev.enabled-dev-features=*`, so `MARKING`),
  with Elasticsearch, and the front on port 3001 (or set `APP_URL`);
- the `setup` project also creates the `manager`, `observer` and `noright` personas: harmless;
- a fake agent unseen for 1 h goes inactive: finished runs and their findings stay, but launching new
  injects needs the seed again (it registers the agents again).

### 3.6 Implementation plan

Fixture first, so the manual checks can start; then one Playwright block per section of §2, each written
from what the manual pass found.

**Phase 1 — Fixture and manual checks**

1. ✅ **Spike** (2026-12-17): one fake agent, the CVE payload, one finding and one vulnerable endpoint
   indexed. Result in §3.2. Not done: seeing it in a list widget (comes with the helpers).
2. ✅ **Helpers** (2026-12-17): the API helpers of §3.1 (dashboard, role, group, payload, fake agent, scenario
   launch), typed with `api-types` (no hand-written types).
3. ✅ **Fixture builder** (2026-12-17): `buildFixture` / `deleteFixture` in `utils/dashboardMatrix.ts`, §1 without
   the chained run: assets, readers, `S1` to `S3`, grants, launch, agents' CVE lines, dashboard and
   widgets, polling until indexed.
4. ✅ **Seed** (2026-12-17, 51 s locally): `dashboard-matrix.seed.spec.ts` (§3.5).
5. **Manual pass** (½ day): §2.1 to §2.3 by hand, on es9. Record the result of each row here (✅ as
   expected, ❌ with what was seen). A ❌ is either a bug (fix or issue) or a wrong expectation (fix the
   row, e.g. M8): the spec is then written against the corrected matrix.

**Phase 2 — Playwright, one block per section**

6. **Marking** (½ day): §2.1 for `red` and `green`, the UI smoke, M17.
7. **RBAC** (¼ day): §2.2.
8. **Grant** (¼ day): §2.3, G8 last.
9. **Known gaps** (steps 14, 16, 17): asserted as today's behaviour with a comment naming the step, so
   they fail and get updated when the step lands.
10. **CI**: the spec runs in the existing e2e job on es9 (default); once by hand on OpenSearch and es8.

**Phase 3 — Chained run**

11. **Chained spike** (½ day): the only chaining e2e today (`infra-chaining.spec.ts`) runs a real agent
    and is skipped on ARM. Check that fake agents can drive a chained run: step 1 dispatched to them,
    their CVE output matched by the step 2 event, step 2 dispatched.
12. **Chained fixture, manual pass, block** (½ day): `SC` added to the builder and the seed, CH1 to CH4
    checked by hand, then §2.4 in Playwright. If fake agents cannot drive it, CH1 to CH4 stay manual
    checks in the plan's §3, said so here.

**DoD**: every row of §2 checked by hand with its result recorded here, then asserted in Playwright,
green in CI; the plan's step 12 points here.

## 4) Out of scope

- Atomic testings (grant key `base_inject_side`): already in `EngineReadScopeGrantIntegrationTest`.
- Security platforms on an expectation (7d): needs a collector; covered by
  `EngineReadScopeResolverIntegrationTest`.
- `MARKING` off: CI runs with every preview feature on; covered by `DashboardMarkingFeatureOffTest`.
- Observations (snapshot export) and the deleted-simulation case (step 15): no screen, API tests.
- The global search: no screen calls `/api/dashboards/search`.
