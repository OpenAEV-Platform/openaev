# Demo: disposable labs — marketplace, VMs, and the three run modes

The demo the team plays at the end of the hackathon, in the UI, on the Java feature.

It walks the whole loop: install the collectors, pick a vulnerable target from the marketplace, provision it on a VM, then run
a real atomic test against it in each of the three run modes — real asset, existing lab VM, and disposable
dry-run VM.

## Setup

- Backend in dev mode on a Mac with `openaev.enabled-dev-features=LAB`, `openaev.lab.max-vms=2` (one VM for
  the kept marketplace target, one for the dry run), `openaev.agent-url=http://host.lima.internal:8080`.
- Lima and Rosetta installed; the Ubuntu image cached once (`./lab.sh create warmup 1`, then
  `./lab.sh destroy warmup` — or raw Lima: `limactl delete --force warmup`, since Lima's subcommand is
  `delete`, not `destroy`) so the first live VM does not pay the ~600 MB image download (see
  [the warmup note](#why-warm-up-the-image)).
- **Collectors installed** (Integrations): **Lima — VM management** (the dev provider) and **Vulhub — VM
  marketplace** (the target catalog).
- **The payload in Threat Arsenal**: create it once from
  [`wordpress-wp2shell-payload.json`](./wordpress-wp2shell-payload.json) so it is listed as a prerequisite
  (the token is read from `openaev-dev/.env`, never printed):

  ```bash
  TOKEN="$(grep -E '^OPENAEV_ADMIN_TOKEN=' openaev-dev/.env | tail -n1 | cut -d= -f2-)"
  curl -sS --fail-with-body -X POST -H "Authorization: Bearer ${TOKEN}" -H 'Content-Type: application/json' \
    --data @brainstorming/hackathon/team-3/disposable-lab/demo/wordpress-wp2shell-payload.json \
    http://localhost:8080/api/tenants/2cffad3a-0001-4078-b0e2-ef74274022c3/payloads | jq -r .payload_id
  ```

- **One real asset** present (any endpoint) to pick as the atomic testing's nominal target in Act 3.
- A terminal open on `limactl list` to show the VMs appearing and disappearing.


## The demo (about 8 minutes)

The story: *a user wants to safely prove a real WordPress exploit — stand up the vulnerable target, run the
exploit, and choose how disposable that target is.*

### Act 1 — VMs: create and provision a target from the marketplace (1–2 min)

Open **VMs**. The marketplace lists what the Vulhub collector brings. Pick **CVE lab — WordPress wp2shell
pre-auth admin creation** and create it.

What happens, live: the **Lima** provider creates a VM (dev mode), then provisions it with the **Docker
recipe** for the vuln — Vulhub's `wordpress/CVE-2026-63030`, pinned, `docker compose up` (PR #10207). Watch the
status move **CREATING → PROVISIONING → INSTALLING** (agent) **→ READY**. Show `vm-…` in `limactl list` and
the new endpoint in Assets > Endpoints with the `lab` chip, agent active.

The VM now runs a real, vulnerable WordPress at `http://localhost:8080` *inside itself* — reachable by its
agent, not exposed on the host (lab VMs forward no ports).

> **Build status: live.** This is the merged provisioning feature. If the image pulls (WordPress + MySQL,
> ~500 MB) make a live create risky, install this VM a few minutes before the demo and narrate the status
> instead.


### Act 2 — Threat Arsenal → atomic testing → run on the existing VM (2 min)

#### Step1. Open **Threat Arsenal**: 
the payload **WordPress wp2shell pre-auth admin creation (CVE-2026-63030 +
CVE-2026-60137)** is listed (the prerequisite created in Setup).


#### Step2. **EXPLAIN the payload:**

An echo only proves that a VM runs a command. The demo test is a real pre-auth exploit chain against a
WordPress target: one a team would never run on a site it keeps, and whose findings are worth showing. The
payload runs Vulhub's published PoC for **CVE-2026-63030 + CVE-2026-60137**.

| Part of the payload | What it does | Why it matters in the demo |
|---|---|---|
| Prerequisite | Installs `python3` and `curl` when missing | It changes the machine before the test even starts: fine on a disposable VM, not on a server you keep |
| Command (`bash`, root) | Fetches the PoC and runs it against the target. Default `run_full_exploit=false`: detection only (`poc.py --check`, a time-based SQL oracle, no account created). `true`: runs the full chain and creates a backdoor administrator | A real pre-auth chain — detection is safe, the full run leaves a backdoor admin behind |
| Output parsers | Two regex rules: the confirmed CVEs as **cve** findings, the created admin as an **admin_username** finding | The run ends with CVE findings on screen — and, on the full run, the account it created |
| Cleanup | Removes the PoC file. The backdoor admin lives in the target's WordPress DB, not on the host | Cleanup **cannot** undo the admin — only destroying the VM removes it |

`target_url` defaults to `http://localhost:8080`: the agent hits the WordPress env running on its own VM. Keep
`run_full_exploit=false` on any VM you are not about to destroy; set it to `true` only on a disposable one.


#### Step3. Create an **atomic testing** 
with it, and pick a **random real asset** as its nominal target — what you would
do today. Once it is created, hit **Launch**: the three run options appear.

1. Run on my real assets
2. **Run on an existing lab VM** ← pick this
3. Disposable dry-run VM

#### Step4. Select **option 2** 
and choose the VM you just installed and provisioned. Set `run_full_exploit=true`. The
agent runs the PoC against its own WordPress target:

- **findings**: the confirmed CVEs (`CVE-2026-63030` critical, `CVE-2026-60137` high), and the backdoor
  **admin** the full chain created;
- the prerequisite, command and cleanup traces. The cleanup cannot undo the admin — it lives in the target's
  DB, so it is still there after the run.

> **Build status: live.** The lab run on an existing VM is the merged feature. Launching the same AT on that
> VM again while a run holds it is refused (one run per lab VM).

### Act 3 — Integrations: two new collector types (1 min)

Open **Integrations**. Two new collector families:

| Collector | What it manages | Options |
|---|---|---|
| **VM management** | *Where* lab VMs are created and run | AWS, Azure, GCP, or **Lima** (local dev only) |
| **VM marketplace** | *What* vulnerable target to provision on a VM | templates: **Vulhub lab**, **GOAD lab**, … |

Say it plainly: one collector says *where* the VM runs, the other says *what* it becomes. For the demo,
**Lima VM management** is installed (we are on a dev Mac) and we focus on the **Vulhub marketplace**. Open the
Vulhub entry to show the catalog of targets it brings.

> **Build status:** the collector pages are the marketplace vision (iteration 2 / XTM Composer, PR #10174). In
> the hackathon build the catalog is served straight to the VMs page — show these pages as the concept, or as
> a mock, whichever is ready.



### Act 4 — The same test, as a dry run (option 3) (2 min)

Now the third option. Launch the atomic testing again and pick **Disposable dry-run VM**. This time the VM
**and its agent are provisioned from scratch for the run**: created, provisioned with the target, agent
installed, the payload runs — then the **VM is destroyed**.

Show the lifecycle on `limactl list`: a fresh `vm-…` appears while the run executes, the findings land, then
the VM is gone. The **endpoint stays in OpenAEV** for history (tagged `lab-destroyed`, agent **inactive**) —
deleting it would delete the test results — but the VM itself is deleted, and the backdoor admin went with
it.

The two options side by side are the point: **option 2** keeps a target you provisioned and reuse; **option
3** is a throwaway, created and destroyed around a single run.

> **Build status: partly mocked.** The disposable VM's create → run → destroy and the kept `lab-destroyed`
> endpoint are the live dry-run feature. Provisioning the chosen Vulhub target on that *disposable* VM reuses
> #10207's recipe but is not yet wired to the dry-run path — wire it, or run Act 4 as the lifecycle (with
> `run_full_exploit=false`) and let Act 2 + Act 3 carry the findings.

### The close: where this goes next

Today's demo already stands up a vulnerable target from the marketplace, on Lima. What grows from here:

| Next | What it adds |
|---|---|
| More marketplace templates | Vulhub, OWASP, VulnHub (one app or machine each); Metasploitable 3 (a full vulnerable host); GOAD, Ludus (multi-VM AD ranges — the AD finding types already exist: `admin_username`, `group`, `computer`, `password_policy`, `delegation`) |
| More VM-management providers | Lima on the dev machine today; AWS, Azure, GCP for shared or cloud labs; Multipass for Windows hosts |
| Dry-run provisioning | Wire the disposable dry-run VM to the marketplace recipe, so option 3 provisions the chosen target from scratch, not only a blank VM |

The provider changes *where* the VM runs; the marketplace changes *what* it becomes; the run mode changes
*how disposable* it is. The three axes are independent.

### Why warm up the image

The very first `limactl start` on a machine downloads the Ubuntu 24.04 cloud image (~600 MB) and sets up
Lima's first-run plumbing; every VM afterwards reuses the cached image and starts in ~40 s. Without the
warmup, the first *live* create pays that cost and can exceed `LimaLabProvider.CREATE_TIMEOUT` (15 min) — which
is the "first VM creation always fails, the second works" you have seen. The warmup (`create warmup 1`, then
`destroy warmup`) pays it once, before the demo. A real fix (pre-pull on startup, or a longer first-create
timeout) is tracked separately.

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
