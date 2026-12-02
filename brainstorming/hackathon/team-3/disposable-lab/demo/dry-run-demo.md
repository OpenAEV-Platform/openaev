# Demo: the dry-run feature (iteration 1)

Chunk 0 of the [implementation plan](../implementation-plan.md). The demo the team plays at the end of the
hackathon, in the UI, on the Java feature. **Each step is scope**: what it shows gets built, what it does not
show is out. The second half fixes the contracts the chunks share, so they start in parallel.

Same loop as [`lab.sh`](./lab.sh), which stays the fallback (Chunk 8 of the plan).

## Setup

- Backend in dev mode on a Mac with `openaev.enabled-dev-features=LAB`,
  `openaev.lab.max-vms=1` (3 by default: 1 so that step 4 hits the quota),
  `openaev.agent-url=http://host.lima.internal:8080`.
- Ubuntu image cached (one `lab.sh create warmup 1`, then `destroy warmup`).
- **One persistent lab VM** for "Run on lab VMs": `./lab.sh create starter 1`, `install starter`,
  `wait starter`. It stands for the starter pack of user story 0, out of iteration 1.
- The payload [`lab-demo-payload.json`](./lab-demo-payload.json) and the atomic testing **EXPOSED
  SERVICES** that runs it on the Linux VMs (see [The demo test](#the-demo-test)).
- Windows: platform, Assets > Endpoints. Terminal: `limactl list`.

## The demo test

An echo only proves that a VM runs a command. The demo test is one a team would hesitate to run on its real
machines, and whose results are worth showing.

| Part of the payload | What it does | Why it matters in the demo |
|---|---|---|
| Prerequisite | Installs a web server (`nginx`) when none is running | It changes the machine before the test even starts: fine on a disposable VM, not on a production server |
| Command (`bash`, root) | Creates the local account `oaev-demo`, lists the accounts with a login shell and the TCP services listening (`ss -Hltnp`) | A persistence-like change and a discovery, harmless but visible |
| Output parsers | Two regex rules on the output: accounts as **username** findings, listening services as **portscan** findings (`host:port (service)`) | The run ends with findings on the screen, not just "ran on vm-…-1" |
| Cleanup | Deletes `oaev-demo` | The question the dry run answers: does the cleanup really undo the test? |

Create the payload once (the token is read from `openaev-dev/.env`, never printed):

```bash
TOKEN="$(grep -E '^OPENAEV_ADMIN_TOKEN=' openaev-dev/.env | tail -n1 | cut -d= -f2-)"
curl -sS --fail-with-body -X POST -H "Authorization: Bearer ${TOKEN}" -H 'Content-Type: application/json' \
  --data @brainstorming/hackathon/team-3/disposable-lab/demo/lab-demo-payload.json \
  http://localhost:8080/api/tenants/2cffad3a-0001-4078-b0e2-ef74274022c3/payloads | jq -r .payload_id
```

Then, in the UI: Atomic testings > Create, pick **Lab demo: new local account and exposed services**, title it
**EXPOSED SERVICES** (its VMs are named `vm-exposed-services-<n>`), and target the persistent lab VM so the
Launch button shows. Add the attack patterns by hand if wanted: T1136.001 (local account), T1087.001 (account
discovery), T1049 (network connections discovery).

Check it once on `lab-starter-1` before the demo: the prerequisite takes 20 to 40 s on a fresh VM (`apt-get`).

## The demo (about 7 minutes)

The story: "I'm not sure about this test yet."

| # | Step | The user does | The demo shows | Story | Chunks |
|---|---|---|---|---|---|
| 1 | The pitch (30 s) | Open EXPOSED SERVICES, show the payload | "This test installs a web server, creates an account and has a cleanup. Before I run it on 500 endpoints, I want to see what it does, what it finds and what it leaves behind. And the shared lab is busy." | — | — |
| 2 | The dialog (30 s) | **Launch now** | The three choices of the mockup, **Run on my real assets** selected | US1 | 5, 6 |
| 3 | Dry run (30 s) | **Disposable dry-run VM**, Launch | One VM per platform of the payload (Linux), within the quota. The copy `[dry-run] EXPOSED SERVICES` opens with "Dry run" and a spinner under its title | US1, US2 | 1–7 |
| 4 | While the VM starts (1 to 2 min) | Switch screens while narrating | `vm-exposed-services-1` in `limactl list` (name Lima here: the tool behind the dev provider), then in Admin > VMs and Assets > Endpoints with the `lab` chip, its agent active. Meanwhile: the quota, by launching a second dry run (refused, with the run that holds the VM) | US1, US3 | 2, 3, 4 |
| 5 | The results (1 min) | The copy, once executed | The prerequisite and command traces; **findings**: the accounts (`root`, `oaev-demo`…) and the listening services (`0.0.0.0:80 (nginx)`, `0.0.0.0:22 (sshd)`…); the cleanup trace | US1 | 7 |
| 6 | The end of the dry run (30 s) | `limactl list`, Assets > Endpoints | The VM is gone with everything the test changed; the results and findings stay; the endpoint stays, tagged `lab-destroyed`, agent **inactive** | US1 | 4 |
| 7 | The confidence step (1 min) | Back on the original: Launch now > **Run on lab VMs**, `lab-starter-1` ticked | The test now runs on a persistent lab VM; launching it again on `lab-starter-1` meanwhile is refused (one run per lab VM). Next stop: real assets | US1, US3 | 5, 6, 7 |
| 8 | Close (1 min) | — | What is out (below), then the catalog slide | — | — |

**Relaunch** (decision 2): "Relaunch now" offers the same three choices and deletes the previous results,
like relaunch today. Not played in the demo.

**If the VM is slow:** start a dry run of EXPOSED SERVICES just before the demo and come back to it at step 5.

### The close: from blank VMs to a catalog of targets

Iteration 1 creates blank Ubuntu VMs: the test brings its own target state. Iteration 2 (XTM Composer and
the VM catalog, PR #10174) creates VMs from a catalog entry, so the target is deliberately vulnerable and
the findings show what a real attack chain would reveal. The PO's candidates:

| Catalog entry | What it brings |
|---|---|
| Vulhub, OWASP projects, VulnHub | One vulnerable application or machine per entry |
| Metasploitable 3 (Rapid7) | A full vulnerable Linux or Windows machine |
| GOAD (Orange Cyberdefense), Ludus (Bad Sector Labs) | Multi-VM Active Directory ranges: the AD finding types already exist (`admin_username`, `group`, `computer`, `password_policy`, `delegation`) |

The providers change how the VMs are created, not the run: Lima on the developer's machine today, then
Multipass for Windows hosts, Ludus (Proxmox) or a cloud.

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
  /** Why this machine cannot create VMs (Lima not installed, Windows); empty if it can. */
  Optional<String> unavailableReason();
  /** The platforms its VMs run: one VM per platform of the payload among them. */
  Set<Endpoint.PLATFORM_TYPE> platforms();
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
