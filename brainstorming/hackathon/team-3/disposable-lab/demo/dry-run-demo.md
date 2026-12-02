# Demo: the dry-run feature (iteration 1)

Chunk 0 of the [implementation plan](../implementation-plan.md). The demo the team plays at the end of the
hackathon, in the UI, on the Java feature. **Each step is scope**: what it shows gets built, what it does not
show is out. The second half fixes the contracts the chunks share, so they start in parallel.

Same loop as [`lab.sh`](./lab.sh), which stays the fallback (Chunk 8 of the plan).

## Setup

- Backend in dev mode on a Mac with `openaev.enabled-dev-features=LAB`, `openaev.lab.provider=lima`,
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
| 5 | Dry run (2 min) | Launch now > **Run on disposable on-the-fly VMs**, Launch | The copy, marked **dry run**, shows "preparing the lab" (creating, installing, waiting for agents). One VM per platform of the payload: ECHO HOSTNAME runs on Linux, so `lab-<run>-1` appears in Assets > Endpoints with the `lab` chip, and in `limactl list`. Then the copy runs on it | US1, US2 | 1–7 |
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

### Launch and relaunch

```
POST /api/tenants/{tenantId}/atomic-testings/{atomicTestingId}/launch
POST /api/tenants/{tenantId}/atomic-testings/{atomicTestingId}/relaunch
```

Optional body; no body is `REAL_ASSETS`, today's behavior:

```json
{ "run_mode": "LAB_VMS", "lab_asset_ids": ["<endpoint id>"] }
{ "run_mode": "DISPOSABLE_VMS" }
```

- `REAL_ASSETS`: unchanged response.
- `LAB_VMS` and `DISPOSABLE_VMS`: the response is the **copy** that runs, with `inject_run_mode` and
  `inject_lab_run` (`{lab_run_id, lab_run_status, lab_run_error}`). The front opens the copy.
- Errors, `409` with a code and the runs in the way:
  - `LAB_QUOTA_EXCEEDED`: `{running_vms, requested_vms, max_vms, lab_runs: [{lab_run_id, inject_id, inject_title}]}`
  - `LAB_VM_BUSY`: `{asset_id, lab_runs: [...]}`
- `400` when a `lab_asset_ids` entry is not tagged `lab` or does not match the payload's platforms, and
  `LAB_PLATFORM_UNSUPPORTED` when the provider can create none of the payload's platforms (Windows, macOS
  in iteration 1), or not in its architecture.

### Lab VMs for an atomic testing

```
GET /api/tenants/{tenantId}/atomic-testings/{atomicTestingId}/lab-vms
```

```json
{
  "lab_vms": [
    { "asset_id": "…", "asset_name": "lab-starter-1", "platform": "Linux", "arch": "arm64",
      "agent_active": true, "busy_lab_run_id": null }
  ],
  "disposable": {
    "vms": [{ "platform": "Linux", "arch": "arm64" }],
    "running_vms": 0, "max_vms": 3, "provider": "lima"
  }
}
```

Endpoints tagged `lab`, not tagged `lab-destroyed`, matching the payload's platforms and architecture.

### Lab run status

`CREATING` → `INSTALLING` → `WAITING_AGENTS` → `RUNNING` → `DESTROYING` → `DONE`, or `FAILED` from any step
(the copy gets an error trace and the VMs are deleted). A `LAB_VMS` run goes straight to `RUNNING`, then
`DONE`.

### `LabProvider`

```java
public interface LabProvider {
  /** Creates the VMs in parallel, from the cloud image, never cloned; hostname = name. */
  void create(List<String> names);
  /** Runs a shell script as root in the VM, returns its output; throws on a non-zero exit. */
  String run(String name, String script);
  void delete(String name);
  /** Names of the VMs that start with the prefix. */
  List<String> list(String prefix);
}
```

VM names: `lab-<first 8 characters of the lab run id>-<n>`, so the endpoints of a run are found by
hostname and orphan VMs at startup by `list("lab-")`.

## Settled at the kickoff

- The agent in a lab VM is installed with the token of the tenant's OpenAEV agent service account, as the
  platform's installer already does (decision 4 of the plan).
- A dry run creates **one VM per platform of the payload** that the provider supports, in the host's
  architecture (decision 5). The user choosing the number of VMs comes later.
