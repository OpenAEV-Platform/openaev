# Demo: the dry-run feature (iteration 1)

Chunk 0 of the [implementation plan](../implementation-plan.md). The demo the team plays at the end of the
hackathon, in the UI, on the Java feature. **Each step is scope**: what it shows gets built, what it does not
show is out. The second half fixes the contracts the chunks share, so they start in parallel.

Same loop as [`lab.sh`](./lab.sh), which stays the fallback (Chunk 8 of the plan).

## Setup

- Backend in dev mode on a Mac with `openaev.enabled-dev-features=LAB`,
  `openaev.lab.max-vms=1` (3 by default: 1 so that step 6 hits the quota),
  `openaev.agent-url=http://host.lima.internal:8080`.
- Ubuntu image cached (one `lab.sh create warmup 1`, then `destroy warmup`).
- **One persistent lab VM** for "Run on lab VMs": `./lab.sh create starter 1`, `install starter`,
  `wait starter`. It stands for the starter pack of user story 0, out of iteration 1.
- The atomic testing **ECHO HOSTNAME**: Command line, Linux, `sh`, writes `ran on <hostname>` to
  `/tmp/oaev-proof.txt`.
- Windows: platform, Assets > Endpoints. Terminal: `limactl list`.

## The demo (about 6 minutes)

| # | Step | The user does | The demo shows | Story | Chunks |
|---|---|---|---|---|---|
| 1 | The pitch (30 s) | — | "I wrote a test. I don't want to run it on our machines, and the shared lab is busy." | — | — |
| 2 | The dialog (30 s) | ECHO HOSTNAME > **Launch now** | The three choices of the mockup, **Run on my real assets** selected | US1 | 5, 6 |
| 3 | Run on lab VMs (1 min) | **Run on lab VMs**, `lab-starter-1` ticked, Launch | The table lists the endpoints tagged `lab` for the payload's platforms (Linux). A copy runs on `lab-starter-1` only, marked as a lab run; the original is untouched | US1, US2 | 1, 5, 6, 7 |
| 4 | One run per lab VM (15 s) | Launch again on `lab-starter-1` while step 3 runs | Refused: the VM is used by the run of step 3, with a link to it | US3 | 5, 6 |
| 5 | Dry run (2 min) | Launch now > **Run on disposable on-the-fly VMs**, Launch | The copy shows "Dry run" with a spinner under its title until it has executed. One VM per platform of the payload: ECHO HOSTNAME runs on Linux, so `vm-echo-hostname-1` appears in Assets > Endpoints with the `lab` chip, and in `limactl list`. Then the copy runs on it | US1, US2 | 1–7 |
| 6 | Quota (30 s) | During step 5, launch a second dry run | Refused: 1 VM running + 1 asked > 1, with the run that holds it | US3 | 4, 5, 6 |
| 7 | The end of a dry run (30 s) | Wait for step 5 to end | The VMs are gone (`limactl list`); the results stay; the endpoints stay, tagged `lab-destroyed`, agents **inactive** | US1 | 4 |
| 8 | Close (30 s) | — | What is out (below), iterations 2 and 3 | — | — |

**Relaunch** (decision 2): "Relaunch now" offers the same three choices and deletes the previous results,
like relaunch today. Not played in the demo.

## In scope, out of scope

| In iteration 1 | Out |
|---|---|
| Atomic testing: Launch now, Relaunch now; Threat Arsenal: Run atomic test | Scenarios, simulations, injects of a simulation, scheduling |
| Linux VMs with Lima, on the developer's machine | Windows hosts (Multipass), Windows and macOS guests, cloud VMs |
| Lab VMs = endpoints tagged `lab` | Starter pack (US0), VM catalog (US7) |
| Lab run and dry-run marks on the copy and the endpoints | Lab findings kept apart (US4: findings refactor #9679, #9680 in progress) |
| Quota of running VMs, one run per lab VM | Per-user quotas, budget; draft payloads (US5), safety assessment (US6) |

## Contracts

To agree at the kickoff, then frozen for the iteration: chunks 5 and 6 build on the API, chunks 2, 3 and 4 on
`LabProvider`. Names are proposals.

### Run mode

`REAL_ASSETS` (default), `LAB_VMS`, `DISPOSABLE_VMS` (the dry run). Stored on the atomic testing that runs,
exposed as `inject_run_mode` in `InjectResultOverviewOutput` and the Atomic testings list.

### Lab runs (as built, Chunk 5)

A new controller, `LabRunApi` (`io.openaev.api.lab`), behind `@RequirePreviewFeature(LAB)`: both routes
answer 404 while `LAB` is off. The `launch` and `relaunch` routes of `AtomicTestingApi` are unchanged: "Run
on my real assets" still calls them.

```
GET  /api/tenants/{tenantId}/atomic-testings/{atomicTestingId}/lab-vms
POST /api/tenants/{tenantId}/atomic-testings/{atomicTestingId}/lab-runs
```

`GET …/lab-vms` (`LabVmsOutput`): the endpoints tagged `lab`, not `lab-destroyed`, of one of the payload's
platforms, with an active agent; busy when an open run holds them. And what a dry run would create.

```json
{
  "lab_vms": [
    { "lab_vm_asset_id": "…", "lab_vm_name": "lab-starter-1", "lab_vm_platform": "Linux",
      "lab_vm_arch": "arm64", "lab_vm_busy": false }
  ],
  "lab_disposable": {
    "lab_disposable_platforms": ["Linux"], "lab_disposable_running_vms": 0, "lab_disposable_max_vms": 3
  }
}
```

`POST …/lab-runs` (`LabRunCreateInput` → 201 `LabRunOutput`):

```json
{ "lab_run_mode": "LAB_VMS", "lab_asset_ids": ["<endpoint id>"], "lab_run_relaunch": false }
{ "lab_run_mode": "DISPOSABLE_VMS", "lab_asset_ids": [], "lab_run_relaunch": true }
```

```json
{ "lab_run_id": "…", "lab_run_mode": "DISPOSABLE_VMS", "lab_run_status": "CREATING",
  "lab_run_inject": "<the copy's id>", "lab_run_vms": [] }
```

- The run executes a **copy**, titled `[dry-run] …` (`DISPOSABLE_VMS`) or `[lab] …` (`LAB_VMS`), launched
  by the user. `LAB_VMS` queues it on the picked VMs at once (`RUNNING`); `DISPOSABLE_VMS` starts
  `CREATING` and `LabRunJob` takes over. With `lab_run_relaunch`, the original is deleted as a relaunch
  does (decision 2). The front opens the copy.
- `400`: a picked asset is not a lab VM of a payload platform, or the provider runs none of the payload's
  platforms. `409`: a picked lab VM is used by an open run, or the quota is reached. The message says why.

### Lab run status

`CREATING` → `INSTALLING` → `WAITING_AGENTS` → `RUNNING` → `DESTROYING` → `DONE`, or `FAILED` from any step
(the copy gets an error trace and the VMs are deleted). A `LAB_VMS` run goes straight to `RUNNING`, then
`DONE`.

### `LabProvider`

```java
public interface LabProvider {
  /** Stored on the lab run: {@code lima}. */
  String name();
  /** Creates the VMs in parallel, from the cloud image, never cloned; hostname = name. */
  void create(List<String> names);
  /** Installs the OpenAEV agent with the installer the platform generates; nothing else runs as root. */
  void installAgent(String name, String installer);
  void delete(String name);
  /** Names of the VMs that start with the prefix. */
  List<String> list(String prefix);
}
```

VM names: `vm-<atomic testing name>-<n>` (`vm-echo-hostname-1`), the next free number when an open run uses
one. The endpoints of a run are found by hostname; leftover VMs are those a lab run recorded and no open run
owns.

## Settled at the kickoff

- The agent in a lab VM is installed with the token of the tenant's OpenAEV agent service account, as the
  platform's installer already does (decision 4 of the plan).
- A dry run creates **one VM per platform of the payload** that the provider supports, in the host's
  architecture (decision 5). The user choosing the number of VMs comes later.
