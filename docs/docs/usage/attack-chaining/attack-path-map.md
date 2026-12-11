# Attack Path Map

Once a chained Simulation has run, the **Attack path** tab reconstructs how the chain actually propagated across your
Assets: which endpoints were reached, in what order, and what Findings resulted along the way.

!!! note

    The **Attack path** tab is only available for chained Simulations (it does not apply to time-based Simulations,
    since they have no chaining logic to reconstruct).

## Follow the run before reading its Attack Path Map

Before the map itself has anything to show, the **Execution** tab is where a chained run actually happens. It combines:

- A **status header** with the run's elapsed time, headline statistics (processed, pending, errors, pending
  validations), and an overall progress track.
- An **attack timeline**, showing when each Inject actually fired.
- A **live execution board**, where Injects move from *up next* to *in flight* to *completed* in real time as the
  Chaining Engine enqueues and resolves them — unlike a time-based Simulation, where the full list is known upfront.

If an expected Action never appears on the board, check whether its Event's conditions are still unmet (see
[Logic Creation](logic-creation.md)) or whether the run hit its [timeout or rate limit](scope-definition.md). Once
enough Actions have executed against your Assets, open the **Attack path** tab to see how the chain actually
propagated.

## What is the Attack Path Map?

The Attack path view is an interactive graph built from the actual executions of your chained run. It connects:

- **Injectors** (square nodes): each executed Action, click to inspect the Inject it ran.
- **Endpoint clusters** (dashed circles): groups of endpoints reached at that point in the chain; click to expand
  them individually.
- **Finding clusters** (pills): groups of Findings produced at that point; click to expand them.
- **Findings** (circles): individual Findings, click for details.

![Attack path view: a chained Simulation's graph, with portscans, SMB shares, and captured credentials](assets/attack-path-map-real-run.png)

Nodes and edges are colored to convey the outcome at a glance:

| Color | Meaning |
|-------|---------|
| Green | Prevented on all endpoints |
| Orange | Detected, or prevented/detected on only part of the endpoints |
{%- if feature_visible("LOGGING_EXPECTATION") %}
| Yellow | Logged only: a security tool recorded the attack, but nothing blocked or detected it |
{%- endif %}
| Red | Neither prevented nor detected |
| Highlighted node | Chokepoint — the most exposed endpoint (highest weighted Finding count) |
| Highlighted edge | Event link — a Finding that triggered the next Action in the chain |
| Primary-colored path | Selected attack path — the path currently highlighted after clicking a node or table row |

{% if feature_visible("LOGGING_EXPECTATION") %}
With Logging, a node takes the worst color of its executions, from worst to best: red, yellow, orange, green. Red then
means the attack was not prevented, detected or logged, and the legend and the execution status say so ("Not
Logged").
{% endif %}

A legend in the bottom-left corner of the graph recalls this color and shape key at any time; it starts collapsed
(showing only the verdict-color dots) and expands on click, and automatically collapses again whenever you open a
detail panel to keep the working area clear.

## Why use it?

- **Understand real propagation**: see exactly which endpoints an automated chain reached, instead of inferring it
  from raw logs.
- **Prioritize remediation with chokepoints**: the **Top chokepoints** card ranks the most exposed endpoints using a
  transparent, weighted score — each endpoint's Finding count is multiplied by its Asset criticality weight
  (`VERY_HIGH` = ×4, `HIGH` = ×3, `MEDIUM` = ×2, `LOW` or unset = ×1) — so a handful of findings on a critical Asset
  can outrank many findings on a low-value one. The card includes an in-app explanation of this scoring. Because a
  chokepoint sits where multiple execution paths converge, fixing it (patching, segmenting, adding detection) tends
  to break the largest number of downstream paths at once — this is what makes it a natural starting point for
  prioritizing remediation work.
- **Prioritize remediation with Findings**: the same logic applies at the Finding level — filter or sort by
  criticality/Finding type to prioritize which individual Findings (a captured credential, an exposed share) to
  address first, independently of whether the endpoint that produced them is a chokepoint.
- **Trace causality**: follow the *Event link* edges to understand which Finding caused which subsequent Action to
  fire.

## How do I do it?

1. Open your chained Simulation and go to the **Attack path** tab. If you opened the Attack path tab from a
   **Scenario** (which can have several chained Simulation runs), a **Simulation** picker at the top lets you switch
   between runs; the graph, summary cards, and chokepoints always reflect whichever Simulation is currently selected.
2. Review the summary cards above the graph: **Discovered assets**, **Discovered Shares**, **Captured Files**,
   **Captured Credentials**, **Discovered Users**, and the **Top chokepoints** card (any other Finding type produced
   by your run gets its own auto-generated card).
3. Use the search bar and filters (kill chain phase, Finding type, criticality) to narrow down the graph.
4. **Pick a chokepoint or a Finding to prioritize**, then follow its path through the map:

    ![How chokepoints are scored: a weighted score (findings × criticality weight) ranking the most exposed endpoints, with the criticality-weight legend below](assets/attack-path-map-chokepoint-scoring.png)

      - Selecting a chokepoint endpoint (or a row in the **Top chokepoints** card) highlights its path across the
        graph in the primary color, so you can see every Action, Event, and Finding that led to it.
      - Selecting a Finding does the same for the path that produced that specific Finding.
      - From there, open the **Injector** node along that path to reach the Action's details and start fixing the
        underlying issue (patch, reconfigure a control, add a detection rule) that let the chain reach that
        endpoint or produce that Finding.

    ![Selected attack path highlighted in the graph, with the endpoint drawer open on the right showing its Findings and Executions](assets/attack-path-map-selected-path-endpoint-drawer.png)

5. Click any node to open its detail panel or hover it for a quick summary:
      - Hovering an **Endpoint** node shows an interactive tooltip with its verdict and a **Details →** button;
        clicking it (or the node itself) opens the endpoint's full detail panel, listing every execution and Finding
        it was involved in. A chokepoint endpoint additionally shows a numbered badge (e.g. "🔥 #1") — hovering the
        badge explains its rank and total weighted Finding count.
      - Clicking an **Injector** node opens the executed Action/Inject and its results.
      - Clicking a **Finding** node opens its detail panel, including the Expectation verdicts and the Action that
        produced it.

    ![Captured Credentials panel: clicking a Finding-type card opens a list of the individual Findings it aggregates, each one clickable to highlight and focus its producing Action on the graph](assets/attack-path-map-endpoint-detail.png)

6. Toggle between the **graph view** and the **table view** (top-right) if you prefer reviewing endpoints as a
   sortable list.
7. Use the fullscreen toggle for a larger working area on complex chains.
8. Use the **Export as PNG** button (next to the fullscreen toggle, in the graph view) to download the map as an
   image. The export always contains the **whole** graph — every node, whatever the current zoom or pan — so it can
   be dropped into a report or a debrief as-is.
9. Use the **Export results as CSV** button (next to **Export as PNG**) to download every execution of the run as a
   spreadsheet. See [Export the results as CSV](#export-the-results-as-csv).
10. Use the **Explore in graph** button to open the Simulation in the
   [exploration graph](../run-and-evaluate/exploration-graph.md), where you can pivot to the identities, Asset groups
   and Findings of each Asset on the chain.

### Reading the legend

The legend in the bottom-left corner recalls every shape and color used on the map:

- **Square** = Injector (an executed Action).
- **Dashed circle** = Endpoint cluster (grouped endpoints, labeled with a `+N` count); expand it to reveal individual
  endpoints.
- **Pill** = Finding cluster (grouped Findings); expand it the same way.
- **Circle** = an individual Finding (or endpoint, once expanded).
- **Green / Orange / Red** = the verdict colors described above (Prevented / Detected or partial / Neither).
{%- if feature_visible("LOGGING_EXPECTATION") %}
- **Yellow** = Logged only.
{%- endif %}
- **Highlighted (violet) node** = a chokepoint.
- **Highlighted edge** = an Event link — the causal connection between a Finding and the next Action it triggered.
- **Primary-colored path** = the attack path currently selected (after clicking a node, a chokepoint, or a table
  row).

It starts collapsed, showing only the verdict-color dots; click it to expand the full key, and it automatically
collapses again whenever you open a detail panel to keep the working area clear.

![Attack path graph showing a full multi-stage chain across two hosts, with the legend visible in the bottom-left corner](assets/attack-path-map-full-graph-legend.png)

## Export the results as CSV

The **Export results as CSV** button downloads the results of the Simulation: one row per execution, in the order
they ran. Use it to share a run outside OpenAEV, to keep a record of it, or to rework it in a spreadsheet.

!!! note

    The results export is an **Enterprise Edition** feature. Without a validated license, the button opens the
    Enterprise Edition dialog instead. See [Enterprise edition](../../administration/enterprise.md).

1. Open the **Attack path** tab of the Simulation.
2. Click the download icon next to **Export as PNG**, in the graph or the table view. The button is disabled until
   the Simulation has its first execution; it turns on by itself while the run goes on.
3. Open the downloaded file in a spreadsheet application.

### What each column holds

| Column | Content |
|--------|---------|
| Step Order | The position of the execution in the run: 1 for the first one that ran. |
| Targeted Asset | The name of the targeted Asset, or the hostname, IP address or value the execution recorded for a target that is not an Asset. |
| Asset Criticality | The criticality of the targeted Asset. |
| Chokepoint | The chokepoint score of the targeted endpoint, as in the **Top chokepoints** card: its Findings × the weight of its criticality. |
| Action ID | The ID of the Payload, or of the Injector contract for an Injector without a Payload. |
| Action Name | The name of the Payload or of the Injector contract. |
| Command/Payload | The command that ran. For a network Injector (Nmap, NetExec…), the command line rebuilt from its traces. |
| Result | **Error** when the Inject failed; otherwise the verdict of the map: **Prevented**, **Detected, not prevented**{% if feature_visible("LOGGING_EXPECTATION") %}, **Logged only** or **Not prevented, detected or logged**{% else %} or **Neither prevented nor detected**{% endif %}. |
| Findings Produced | The number of Findings the execution produced. |
| Terminal Output | The output of the execution, cut after 20,000 characters (the cell then ends with `[Output truncated after 20,000 characters]`). |
| Error Message | The error messages of the Inject that concern this execution: those of its agent, those an Injector reported on its Asset, and those about the whole Inject. |
| Agent/Executor | The agent that ran the execution, with its privilege, or the Injector. |
| Remediation Note | The remediation note of the Action. |
| Start Time | When the execution started, in UTC (ISO 8601). |
| End Time | When it ended, in UTC (ISO 8601). |
| Duration (ms) | Its duration in milliseconds. |

### How the file protects sensitive values

- **Credentials are masked.** Every credential found on an Asset is masked in the command, the terminal output and
  the error messages of that Asset's rows, as on the map. A secret that crosses the 20,000-character limit is cut
  before it, never written in part.
- **Formulas are neutralized.** A cell whose value starts like a formula (`=`, `+`, `-`, `@`, a tab or a line break)
  gets a leading `'`, so a spreadsheet shows it as text instead of running it. Outputs come from the targets, so
  their content is not trusted.

### File name

The file is named `<Simulation>_results_<date and time in UTC>_<clearance>.csv`.
{% if feature_visible("MARKING") %}
The file holds what you can see on the map: the executions hidden from you by their markings are not in it. Its
last part names your clearance when you exported it (the highest marking of each type you can read, or
`unrestricted` / `none`), so whoever receives the file knows which data it can contain. For example,
`Quarterly_pentest_results_202612110700_TLP_AMBER.csv` was exported by a user who can read up to TLP:AMBER.
{% endif %}

### How it differs from the table view export

The **Export CSV** button of the table view downloads another file, `attack-path-chokepoints.csv`: one row per
exposed endpoint, with its rank, criticality, Findings by type and chokepoint score. Use it to prioritize
remediation by endpoint; use the results export to review each execution of the run.

## Example: tracing a credential discovery chain

Following the chained logic built in [Logic Creation](logic-creation.md#example-chaining-a-credential-discovery-attack)
(`Nmap TCP Connect Scan` → Event "Port Validation" → `NetExec FTP Anonymous Get File` → Event "Credential
Validation" → `NetExec SMB Share Listing (auto creds)`), here is how that same run reads once it has actually
executed:

- `Nmap TCP Connect Scan` runs against the target Asset and reports an open port, producing a portscan Finding.
- Because the "Port Validation" Event's condition is satisfied, `NetExec FTP Anonymous Get File` fires next and
  retrieves a file over an anonymous FTP session that exposes a credential.
- Because the "Credential Validation" Event's condition is satisfied, `NetExec SMB Share Listing (auto creds)`
  fires last, reusing that credential to list SMB shares on the target.
- The endpoint where the credential was exposed is highlighted as a **chokepoint**: it is the single point every
  downstream path depends on, so remediating it (removing anonymous FTP access) closes every path that depends on
  it at once.

Clicking the endpoint opens its detail panel, showing both Actions that reached it. Following the **Event link** edge
backward from `NetExec SMB Share Listing (auto creds)` to `NetExec FTP Anonymous Get File` confirms exactly which
step exposed the credential that made the lateral validation possible in the first place.

![Attack path graph zoomed on the credential-discovery chain: an Nmap scan feeding NetExec SMB Share Listing and NetExec FTP File Listing across four endpoints, all converging on a captured username Finding](assets/attack-path-map-legend-expanded.png)

## What's next?

- [Logic Creation](logic-creation.md): adjust your Events and Actions based on what you observed.
- [Scope Definition](scope-definition.md): revisit the Assets, timeout, and rate limit that bounded this run.
- [Attack Chaining overview](overview.md): back to the feature hub.
- [Findings](../run-and-evaluate/findings/findings.md): explore Findings platform-wide, beyond a single chained run.
