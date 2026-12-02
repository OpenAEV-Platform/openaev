# Disposable lab — Brainstorming and Technical Design

**Hackathon 2026, team 3** — 2 days, 2 developers, 1 PO.

**Source idea**: [Disposable lab](https://app.notion.com/p/filigran/Disposable-lab-40d8fce17f2a8102892ec9d78d0e575b)
(Notion). *Start 2 or 3 VMs with an agent, run the test, then delete everything. Demo: test a new scenario
without touching any real machine.*

> **POC scope, in one line**: in **dev mode**, a **built-in injector** creates and destroys **Linux VMs** on the
> developer's machine, with **Lima** (macOS and Linux hosts) or **Multipass** (Windows hosts). The injector
> moves to the XTM Composer catalog in iteration 2 (§6); cloud VMs and the GOAD lab v3 come in iteration 3
> (§7).

**Existing labs** (Notion), not used by the POC:

- [OpenAEV Vulnerable Lab v3](https://app.notion.com/p/2d18fce17f2a809db7dce3cbe9ab4093) — full GOAD on
  Azure: 6 target VMs (5 Windows, 1 Linux) in 3 AD domains, one EDR per machine, 4 SIEMs. Persistent,
  restored every night from golden snapshots by OS-disk swap.
- [OpenAEV Agent Lab (dev)](https://app.notion.com/p/3de8fce17f2a813bafc5d8be9f86d44d) — 8 standalone
  Windows and Linux VMs on the Filigran Dev Azure subscription, Terraform + Ansible, golden snapshots on demand.

Their infrastructure code is in no Git repository (checked in `OpenAEV-Platform`, `FiligranHQ` and
`Filigran-Customers` on 2026-12-01): the Agent Lab's Terraform and Ansible are on the lab owner's machine
(`/Users/seb/openaev-agent-lab/`, per its Notion page); Vulnerable Lab v3 is upstream
[GOAD](https://github.com/Orange-Cyberdefense/GOAD) plus additions and a reset runbook kept in Azure. The POC
writes its own provisioning code.

**Similar products**: Cyberbit (cyber range), XM Cyber (digital twin),
[Airbus CyberRange](https://www.cyber.airbus.com/fr/produits/cyberrange) (IT/OT simulation and training; SaaS,
on-premise or mobile kit; a hub of 150+ ready-made VMs, topologies and scenarios; "life generators" for user
activity). See §11.

---

## 1. The problem

To test an atomic testing or a scenario today, a user targets real endpoints:

- **Production machines**: a new or untrusted payload can break them. The Agent Lab lost its `debian12` VM
  to an `rm -rf /` inject sent from a demo platform.
- **A shared lab** (Vulnerable Lab v3): every user runs on the same machines, leftovers stay until the
  nightly reset, and two people testing at the same time pollute each other's results.

What the user wants: **a clean, private set of machines, ready in minutes, gone after the test**.

## 2. Scope: three iterations

The hackathon delivers iteration 1. Iterations 2 and 3 are the path to a product.

| | **Iteration 1 — dev mode** (the hackathon, §5) | **Iteration 2 — XTM Composer catalog** (§6) | **Iteration 3 — cloud VMs, GOAD lab v3** (§7) |
|---|---|---|---|
| **Where the platform runs** | Dev mode: the backend on the developer's machine (IDE or `mvn`) | Any: Docker, Kubernetes, SaaS | Any |
| **Switched on by** | The `LAB` feature flag, off by default (`openaev.enabled-dev-features=LAB`) | The same flag, and the catalog entry deployed | The same flag, removed once the feature ships |
| **Who creates the VMs** | The lab run job in `openaev-api`, through `LabProvider` | The "Disposable lab" injector, a container from the catalog, deployed by XTM Composer | The same injector, with cloud providers |
| **Where the VMs run** | The developer's machine: Lima (macOS, Linux hosts); Windows hosts later (Multipass) | The machine where XTM Composer runs the injector container | A cloud account (Azure first), in an isolated network per lab |
| **Guest OS** | Linux (Ubuntu 24.04) | Linux | Linux, Windows; GOAD-Light (AD) from the v3 golden snapshots |
| **Cloud credentials in the platform** | None needed | None: the injector's configuration, held by XTM Composer | None |
| **Entry point** | The launch dialog of an atomic testing: real assets, lab VMs, or disposable VMs (the dry run) | Same | Same, then simulations and scenarios |
| **Quota and TTL** | Maximum lab VMs of open runs per tenant (`openaev.lab.max-vms`), step timeouts | Per injector instance | Per user and per tenant, TTL, budget |
| **Marked as a dry run** (§5.7) | The copy titled `[dry-run]`, "Dry run" under its title; endpoints tagged `lab` | Same | A first-class flag, excluded from dashboards and coverage, with a targeting guard |

**Why a launch choice, not injects** (changed from the first design, where "Create lab" and "Destroy lab" were
injects of a scenario): the user story starts from the launch of an atomic testing, and a copy keeps the
original's targets intact. The `LabProvider` contract stays across the three iterations: only its
implementation moves, from the platform (1) to a catalog connector (2), and gains cloud providers (3).

## 3. The loop

| Step | What happens | Exists today? |
|---|---|---|
| 1. Start the VMs | One Linux VM per payload platform on the developer's machine | Built: `LabProvider` (§5.4) |
| 2. Install and register the agent | Run the platform's Linux service installer in each VM | Yes: `/agent/installer/openaev/linux/service` (tested from a Lima VM) |
| 3. Target the lab | The copy targets exactly the lab's endpoints | Built: found by hostname (§5.3); `lab.sh` used a dynamic asset group |
| 4. Run the test, give results | The copy is queued, then executed as any atomic testing | Yes: atomic testings, results, expectations |
| 5. Clean up | Delete the VMs, keep the results | Half: VM deletion is new; never delete the endpoints (§5.6) |
| 6. Quota | Limit the number of lab VMs | Built: `openaev.lab.max-vms`, checked at launch and by the job |

## 4. Where the VMs run (iteration 1)

| Developer's OS | Provider | Create | Run a command inside | Delete | Ready in |
|---|---|---|---|---|---|
| macOS (Apple silicon), Linux | **Lima** | `limactl start --name=vm-<atomic testing>-<n> --tty=false template:ubuntu-24.04` | `limactl shell --workdir / <vm> sudo sh` | `limactl delete --force <vm>` | 1–2 min (verified on an M4) |
| Windows | **Multipass** | `multipass launch 24.04 --name vm-<atomic testing>-<n>` | `multipass exec <vm> -- sudo sh` | `multipass delete --purge <vm>` | 1–2 min (to check on day 0) |

Lima also runs on Windows, but only with an experimental WSL2 mode: Multipass is the supported choice there.

**Every VM is created from the cloud image, never cloned** (see §4.1). Both tools download the Ubuntu image
once and cache it.

**How a VM reaches the backend** running on the same machine:

- Lima: `http://host.lima.internal:8080` (verified on 2026-12-01: the agent installed and registered from a
  Lima VM).
- Multipass: the host's address on the Multipass network (on Windows, the Hyper-V switch). To check on day 0.

The platform gives agents its own URL (`http://localhost:8080` in dev mode), which inside a VM points to the
VM itself. It is in the installer **and in every job**: the command an agent runs downloads the implant from
that URL and the implant reports to it. Rewriting the installer is not enough (found on 2026-12-01: the agent
registered, then every atomic testing stayed Pending with an empty implant file). The fix exists:
`openaev.agent-url`, the URL agents use when it differs from `openaev.base-url`, set to the URL the VMs use.
It applies to every agent of the platform, so agents that cannot resolve `host.lima.internal` (the Docker
`linux-oaev-agent` of `openaev-dev`) stop working while it is set.

### 4.1 Agent identity: why lab VMs must not be clones

**How the platform tells machines apart.** When the OpenAEV agent starts, it computes a machine ID: a hash
of identifiers read from the machine. It sends this ID when it registers, then again with every heartbeat
(every 2 minutes). The platform (`EndpointService.register`) uses it to find the endpoint:

1. an endpoint already has an agent with this ID → this is the same machine: update that endpoint (the
   hostname is overwritten, the IP and MAC addresses are added to its lists);
2. otherwise, an endpoint already has one of the agent's MAC addresses → attach the agent to that endpoint;
3. otherwise → create a new endpoint.

**What the ID is made of depends on the OS**:

| OS | Machine ID computed from | Stored |
|---|---|---|
| Linux | `/etc/machine-id` only | In a file on the disk |
| Windows | SMBIOS UUID, BIOS and baseboard serials, CPU ID | In the (virtual) hardware |
| macOS | Serial number, hardware UUID | In the hardware |

**The problem**: two Linux VMs with the same `/etc/machine-id` send the same machine ID, so the platform
sees **one machine**:

- one endpoint for both VMs, whose hostname switches between the two with each heartbeat, and whose MAC
  list holds the addresses of both;
- an inject that targets it runs on **whichever VM asks for work first** (agents poll every 30 seconds),
  and the platform reports it on the single endpoint: nobody can tell which VM ran it;
- for a lab of N VMs: fewer endpoints than VMs, the asset group never fills up, and the test runs on one
  VM only.

**When two VMs share a machine-id**: `/etc/machine-id` is generated at the first boot of a system, then kept
on the disk. A VM **cloned** from another (`limactl clone`, a disk snapshot, a "golden" image taken after
first boot) copies it, **even if the agent is installed after cloning**: the agent reads the machine-id the
clone inherited. A VM **created** from the cloud image boots for the first time and gets its own. Checked
with Lima on 2026-12-01:

| VM | Made with | machine-id |
|---|---|---|
| vm1 | `limactl create` | `a955c396…` |
| vm2 | `limactl clone vm1` | `a955c396…` (same: the agents of vm1 and vm2 became one endpoint) |
| vm3 | `limactl create` | `9b3c3d27…` (new) |

Windows does not have this problem when the cloud gives each new VM its own virtual hardware: on Azure, a
VM created from an image gets a new SMBIOS UUID, so a new machine ID.

**Rules for the providers**:

- create every VM from the cloud image; never clone a VM that has booted;
- never put the agent in an image: install it after the VM starts;
- if a later provider clones a prepared image for speed, empty `/etc/machine-id` in that image first.

Rule 2 of the matching (a known MAC address) does not hit the POC: new VMs get new MAC addresses.

## 5. Design (iteration 1) - dev mode

### 5.1 Overview

As built. The entry point is the launch dialog of an atomic testing, not injects in a scenario: the run
executes a **copy** of the atomic testing, so the original keeps its targets.

```mermaid
flowchart LR
    subgraph DEV["Developer's machine"]
        subgraph BACK["Backend (dev mode, LAB flag on)"]
            API["LabRunApi<br/>lab-vms, lab-runs, lab-run"]
            SVC["LabRunService<br/>(lab_runs)"]
            JOB["LabRunJob<br/>every 30 s"]
            PROV["LabProvider<br/>LimaLabProvider"]
            API --> SVC
            JOB --> SVC
            JOB --> PROV
        end
        PROV -- "limactl" --> VMS["Lab VMs<br/>vm-echo-hostname-1"]
        VMS -- "register, heartbeat, jobs<br/>(host.lima.internal:8080)" --> BACK
    end
    UI["Launch dialog:<br/>real assets / lab VMs / dry run"] --> API
    BACK -- "stream: lab run steps" --> PAGE["The copy's page:<br/>Dry run + spinner"]
```

### 5.2 Data model

One new tenant-scoped entity, `LabRun` (tables `lab_runs` and `lab_runs_assets`, migration
`V6_20261202090000000__Add_lab_runs`). Nothing changes on `injects`, `assets` or `agents`: an atomic testing
runs on its real assets unless a lab run points at it.

```mermaid
classDiagram
    direction LR
    class LabRun {
        <<TenantBase, Auditable>>
        String id
        LabRunMode mode
        LabRunStatus status
        String provider
        String[] vms
        String error
        Instant createdAt
        Instant updatedAt
        Instant endedAt
    }
    class LabRunMode {
        <<enumeration>>
        REAL_ASSETS
        LAB_VMS
        DISPOSABLE_VMS
    }
    class LabRunStatus {
        <<enumeration>>
        CREATING
        INSTALLING
        WAITING_AGENTS
        RUNNING
        DESTROYING
        DONE
        FAILED
    }
    class Inject {
        User launchedBy
    }
    class Endpoint {
        String hostname
    }
    class Agent {
        AgentStatus status
    }
    class Tag {
        String name
    }
    class Tenant
    LabRun --> "1" Tenant : tenant_id
    LabRun --> "0..1" Inject : lab_run_inject, the copy that runs
    LabRun --> "*" Asset : lab_runs_assets, the lab endpoints
    LabRun ..> LabRunMode
    LabRun ..> LabRunStatus
    Asset <|-- Endpoint
    Asset --> "*" Agent : ACTIVE, INACTIVE once destroyed
    Asset --> "*" Tag : lab, lab-destroyed
```

| Field | Rule |
|---|---|
| `mode` | `LAB_VMS` or `DISPOSABLE_VMS` (the dry run). `REAL_ASSETS` is never stored: it is the absence of a lab run |
| `status` | `CREATING` to `DESTROYING` are the open steps (`LabRunStatus.OPEN`): an open run counts in the quota and holds its lab endpoints, one run per lab VM. A `LAB_VMS` run goes from `RUNNING` to `DONE` |
| `inject` | The copy of the atomic testing that runs; the original is never retargeted. Who launched it is the copy's `inject_launched_by`. `ON DELETE SET NULL` |
| `vms` | The VMs the provider created, one per platform of the payload; their names are their hostnames, `vm-<atomic testing name>-<n>` |
| `assets` | The lab endpoints the copy targets. Never deleted (§5.6): tagged `lab`, then `lab-destroyed`, their agents set `INACTIVE` |
| `tenant` | Reads are gated by the statement inspector (`TxCtx`); `lab_runs_assets` has no `tenant_id`, as `injects_assets` |

`LabRunRepository` declares only what the chunks use:

| Query | Used by |
|---|---|
| `findByTenantIdAndStatusIn(tenant, OPEN)` | The quota (Chunk 5) and the lab run job (Chunk 4) |
| `findByTenantIdAndStatusInAndAssetIdIn(tenant, OPEN, endpoints)` | A lab VM held by another run is refused (Chunk 5) |
| `findByTenantIdAndInjectId(tenant, inject)` | The run mode of an atomic testing and its dry-run mark (Chunks 5, 7) |

### 5.3 The launch and the lab run job

**Behind the `LAB` feature flag** (`PreviewFeature.LAB`, off by default), the only switch: while it is off, the
new routes answer 404, the job does nothing and the front shows today's screens. **Never enabled outside dev
mode**: the backend runs `limactl` on its own machine.

**Configuration** (`application.properties`): `openaev.lab.max-vms=3` (VMs of open runs, per tenant). The VMs
reach the platform at the existing `openaev.agent-url` (§4): a run fails, before any VM is created, when it is
unset or `localhost`.

**API** (`LabRunApi`, `io.openaev.api.lab`), next to the unchanged `launch` and `relaunch`:

| Route | Does |
|---|---|
| `GET …/atomic-testings/{id}/lab-vms` | The lab VMs of the payload's platforms (endpoints tagged `lab`, not `lab-destroyed`, active agent), busy or not, and what a dry run would create: platforms, quota, and why the machine cannot create VMs (`lab_disposable_unavailable_reason`) |
| `POST …/atomic-testings/{id}/lab-runs` | Copies the atomic testing (`[dry-run] …` or `[lab] …`, launched by the user, no target) and creates the run. `LAB_VMS`: queued at once on the picked VMs. `DISPOSABLE_VMS`: `CREATING`, the job takes over. `lab_run_relaunch` deletes the original, as relaunch does. 400: not a lab VM, no platform to create, machine cannot create VMs. 409: lab VM busy, quota reached |
| `GET …/atomic-testings/{id}/lab-run` | The run of a copy, for its page; 404 for an atomic testing on real assets |

**The job** (`LabRunJob`, every 30 s) moves each open run one step. The provider calls take seconds to minutes:
they run outside any transaction, between the short tenant-scoped transactions of `LabRunService`.

| Status | Step | Next |
|---|---|---|
| `CREATING` | Checks the machine (`unavailableReason`), `openaev.agent-url` and the quota; names one VM per platform of the payload the provider runs, `vm-<atomic testing>-<n>` (the next free number when an open run uses one); creates the VMs | `INSTALLING` |
| `INSTALLING` | Runs the platform's Linux installer in each VM, with the tenant's agent service account token | `WAITING_AGENTS` |
| `WAITING_AGENTS` | Once every VM's endpoint has an active agent: tags them `lab`, links them to the run, queues the copy on them only. Fails after 10 minutes | `RUNNING` |
| `RUNNING` | Waits for the copy to end (not draft, queued, executing or pending). Fails after 30 minutes. A `LAB_VMS` run is then `DONE` | `DESTROYING` |
| `DESTROYING` | Tags the endpoints `lab-destroyed`, sets their agents `INACTIVE` (§5.6), deletes the VMs | `DONE`, or `FAILED` when an error was recorded |

A failure records `lab_run_error` and sends the run to `DESTROYING`: a failed run leaves no VM behind. While
runs are open, the job also deletes the VMs a lab run recorded that no open run owns (a crash); a VM made by
hand is never touched.

### 5.4 The provider

```java
public interface LabProvider {
  String name();                                    // stored on the lab run
  Optional<String> unavailableReason();             // not installed, unsupported system; empty if usable
  Set<Endpoint.PLATFORM_TYPE> platforms();          // one VM per payload platform among these
  void create(List<String> names);                  // in parallel, from the cloud image; hostname = name
  void installAgent(String name, String installer); // the platform's installer, the only script run as root
  void delete(String name);
  List<String> list(String prefix);
}
```

`LimaLabProvider` runs `limactl` through `CommandRunner` (a command, its input, a timeout): Ubuntu 24.04,
Linux only. No generic "run a script": the provider runs the platform's agent installer, and its own hostname
step after `create`. Names reach a root shell, so only lowercase letters, digits and dashes are accepted.
`unavailableReason` runs `limactl --version` (a success is kept, a failure checked again after a minute) and
says that Windows is not supported. Multipass (Windows hosts) is not built; cloud providers come in
iteration 3 (§7).

### 5.5 The copy's page

- Under the title (in `InjectHero`), "Dry run" (or "Lab run") with a spinner until the copy has executed.
- Configure and Launch hidden while the lab is prepared.
- `LabRun` is streamed (`lab_run_inject` in its JSON): the page reloads the copy when the run moves, on top of
  its own 5-second refresh. Known exposure: the stream filters by tenant and markings only, so every user of
  the tenant receives lab run events; the run could later inherit the markings of its copy.

### 5.6 Never delete the lab's endpoints

`injects_assets`, `injects_expectations`, the expectation traces and `agents` reference `assets` with
`ON DELETE CASCADE`: deleting the endpoints erases the test's results. The destroy step tags them
`lab-destroyed` and **sets their agents `INACTIVE`**. Cleaning them up later is a product question (§12).

**Why set the agents inactive**: `agents.agent_status` (`ACTIVE`, `INACTIVE`) is stored, not computed. Only
`AgentInactivityMonitorJob` sets `INACTIVE`, every 5 minutes, for agents silent for 1 hour
(`Agent.ACTIVE_THRESHOLD_MILLIS`, a constant). Without it, a destroyed lab shows active agents for up to an
hour, and an inject that still targets them waits for an implant that will never run. An inactive agent is
skipped at execution with a terminal `AGENT_INACTIVE` trace (`ExecutionExecutorService`), so the test does
not hang.

- **Reuse `INACTIVE`**, no new status: it is the true state (no heartbeat will come), and the `lab-destroyed`
  tag says why. A `DESTROYED` value would need a migration, the front, the Elasticsearch mapping and the
  XtmOne health counts that read `INACTIVE`.
- **How**: in the same transaction as the tag, `AgentService.deactivateAgentsOfAssets`, without the inactivity
  monitor's "coverage gap" audit event: the agent was removed on purpose.
- **If a VM comes back** and registers to the same endpoint, its registration sets the agent `ACTIVE` again
  (`EndpointService.register`).
- **No API sets an agent's status**: `lab.sh` writes it in the dev database. Iteration 3 needs one, since a
  cloud provider deletes VMs outside the platform too.

### 5.7 Mark every lab run as a dry run

A test run in a lab is a **rehearsal**: it says whether the payload executes and does what it should, not
how the organization's real machines are protected. Its results must never be read as real results.

**What goes wrong without a mark**:

- dashboards, security coverage and the MITRE ATT&CK matrix count the lab run as if it had been played on
  the real fleet: a payload that succeeded on a bare lab VM shows up as a gap;
- the lab endpoints appear in the asset inventory next to production machines, and findings produced on
  them (output parsers) look like findings on real assets;
- nobody can tell afterwards which simulations were rehearsals.

**Iteration 1, as built**:

| What | Mark | Set when |
|---|---|---|
| The copy that runs | Title `[dry-run] …` (`[lab] …` on lab VMs); "Dry run" under its title (§5.5); a lab run points at it | The run is created |
| Each lab endpoint | Tag `lab` (then `lab-destroyed`, §5.6) | Its agent registers, before the copy is queued |

The original atomic testing is never run: its results stay those of real assets. The results of a dry run
stay attached to the copy and to endpoints tagged `lab`, so a user can filter them out of a dashboard or the
endpoints list.

**Later (iteration 3): a first-class flag** instead of tags, which a user can remove by mistake:

- a dry-run flag on the simulation or atomic testing, set by the platform when its targets are lab endpoints,
  and shown as a badge;
- dry runs **excluded by default** from dashboards, security coverage, the MITRE matrix and findings, with a
  filter to show them;
- a **guard**: a dry run refuses targets that are not lab endpoints, so an untrusted payload tested "in the
  lab" can never reach a real machine by a targeting mistake.

**Naming** (decided, implementation plan decision 1): "dry run" means a run on disposable VMs only; a run on
lab VMs is a "lab run". The autonomous engine's plan mode (`AutonomousRunStatus`) also says dry run for an
attack path designed **without executing** it: a lab dry run does execute, on disposable machines.

## 6. Design (iteration 2) - XTM Composer catalog

**Goal**: the platform no longer runs anything on its host. The "Disposable lab" injector becomes a
container listed in the catalog, which an admin deploys like any other integration.

### 6.1 How the catalog and XTM Composer work today

- **The catalog** is a manifest shipped with the platform
  (`openaev-api/src/main/resources/catalog/catalog-integrators.json`, 48 entries on 2026-12-01: 32 collectors,
  16 injectors), loaded at startup (`CatalogConnectorIngestionRunner`) or synchronized from an uploaded
  manifest (`CatalogSyncApi`). Each entry gives a container image (`openaev/injector-censys`…), a version, a
  `config_schema` (JSON Schema of the configuration form) and `manager_supported`.
- **A connector instance** is one deployment of a catalog entry: its configuration values, encrypted when
  secret, and a requested status (started, stopped).
- **XTM Composer** is a separate Filigran service. It registers with the platform
  (`POST /api/xtm-composer/register`), reads the instances it manages
  (`GET /api/xtm-composer/{id}/connector-instances`: image, configuration, requested status), runs each one
  as a container, and reports its status and logs back.
- **An external injector**, once started, registers its contracts with the platform and receives its
  executions on its own RabbitMQ queue. It reports results through the execution callback
  (`POST /api/injects/execution/callback/{injectId}`).

### 6.2 What changes from iteration 1

```mermaid
flowchart LR
    ADMIN["Admin: catalog > Disposable lab<br/>configure, start"] --> PLAT["Platform"]
    COMP["XTM Composer"] -- "read instances,<br/>report status" --> PLAT
    COMP -- "run container" --> INJ["Disposable lab injector<br/>(Python, pyoaev)"]
    PLAT -- "executions<br/>(RabbitMQ)" --> INJ
    INJ -- "callback, asset group,<br/>tags (API)" --> PLAT
    INJ -- "provider API" --> VMS["Lab VMs"]
    VMS -- "register, jobs" --> PLAT
```

| | Iteration 1 | Iteration 2 |
|---|---|---|
| Provider code | Java, `LimaLabProvider` in `openaev-api` (`io.openaev.lab.provider`) | Python with `pyoaev`, in the `OpenAEV-Platform/injectors` repository (where the other injectors live), image `openaev/injector-disposable-lab` |
| Contract | The `LabProvider` interface (§5.4) | The same operations, reached through the connector (implementation plan, Chunk 11) |
| Configuration | `application.properties` | The catalog entry's `config_schema`: provider, provider credentials (secret), the platform URL the VMs use, maximum VMs |
| Execution | `LabRunJob` in the backend, calling the provider | The job stays in the backend; the provider calls go to the connector |
| Built-in Lima provider | Behind the `LAB` flag, dev only | Removed, or kept for development (implementation plan, iteration 2 question 4) |

### 6.3 The catch: a container cannot drive Lima or Multipass

Lima and Multipass create VMs on the machine they run on. From inside a container started by XTM Composer,
they are out of reach (nested virtualization, host sockets). So iteration 2 needs a provider the container
can reach **over the network**:

- **For development**: run the Python injector directly on the developer's machine
  (`python -m disposable_lab`), not in a container. Lima and Multipass keep working.
- **For a deployed instance**: a provider with an API. Either a cloud (iteration 3), or an on-premise
  hypervisor with a REST API (Proxmox VE, vSphere) for customers who keep labs in-house. The first one built
  decides when iteration 2 is usable outside dev.

Iterations 2 and 3 can therefore ship together: iteration 2 is the packaging, iteration 3 the first provider a
container can reach.

## 7. Design (iteration 3) - cloud VMs and GOAD lab v3

**Goal**: labs in a cloud account, with Linux and Windows guests, and an Active Directory lab cloned from
the Vulnerable Lab v3 golden snapshots.

### 7.1 Cloud provider (Azure first)

Azure first, because both existing labs run there and the team knows its constraints (France Central, `v2`
SKUs, NAT gateway, RSA SSH keys: see the Agent Lab page).

| Operation | Azure |
|---|---|
| create | One **resource group and VNet per lab**; VMs from marketplace images (Ubuntu, Windows Server); no public IP, outbound through a NAT gateway; never peered with another network |
| install agent | The agent installer at first boot: cloud-init on Linux, Custom Script Extension (PowerShell installer) on Windows |
| delete | Delete the resource group: one call removes every VM, disk, NIC and IP of the lab |
| list | Resource groups tagged `openaev-lab=<name>` |

**State lives in the cloud tags**, not in the injector: each resource group carries `openaev-lab`,
`openaev-tenant` and `openaev-expires-at`. The injector stays stateless; a periodic sweep deletes expired
labs (the TTL), even after a crash.

**The VMs must reach the platform**: a SaaS platform has a public URL; an on-premise platform needs a route
(private link, VPN, tunnel). This decides which customers can use cloud labs.

**Agent identity**: VMs created from marketplace images get their own `/etc/machine-id` (Linux) and a new
SMBIOS UUID (Windows), so one endpoint per VM (§4.1).

### 7.2 GOAD-Light from the Vulnerable Lab v3 golden snapshots

Rebuilding GOAD (`goad.py`) takes hours: a disposable AD lab has to come from the v3 golden snapshots, the
way the nightly reset already restores them. Template: `kingslanding` (DC), `winterfell` (DC),
`castelblack` (IIS, MSSQL), enough for Kerberoasting `sql_svc` and the ACL chain. Ready in 15–20 minutes
(estimate).

Constraints, from the v3 page:

- **Its own resource group and VNet, never peered** with the persistent lab: GOAD is wired to static IPs
  (`10.66.x.x`) and hostnames, and a cloned DC on the same network breaks the real one.
- **The machines of a domain are cloned together**, from snapshots taken at the same moment, and started in
  order: DCs first (with an LDAP check), members after.
- **The snapshots contain the EDR agents**: a clone has the same EDR identity (CrowdStrike AID, SentinelOne
  UUID) and the same hostname as the persistent machine. The lab measures **execution, not detection**.
- **Leave out `lx01`** (`dragonstone`, Linux): a clone keeps its machine-id and becomes one endpoint with
  the persistent `dragonstone` in OpenAEV (§4.1).
- **Do the snapshots contain the OpenAEV agent?** If yes, the agent must be removed or re-keyed in the clone;
  if no, install it at boot like any other template.
- The snapshots live in the demo tenant (`filigrandemo.onmicrosoft.com`): copying them to the subscription
  that runs the labs is a one-time step.

### 7.3 Also in iteration 3

- **"Test in a lab" button** on atomic testings: creates the lab, runs the atomic testing on its asset group,
  destroys it, without building a scenario. Needs a `Lab` entity (tenant-scoped) for the status timeline.
- **Per-user and per-tenant quota, budget alert.**
- **macOS guests**: Azure has none. Lima on Apple silicon (to check) or AWS EC2 Mac (dedicated hosts, 24-hour
  minimum allocation).

## 8. The end-to-end demo (iteration 1)

The demo, step by step, and its setup are in [`demo/dry-run-demo.md`](./demo/dry-run-demo.md). Record a video
of the full run on day 2 morning as a fallback; [`demo/lab.sh`](./demo/lab.sh) plays the same loop through the
API if the UI is not ready.

## 9. Delivery plan (iteration 1)

The chunks, their status and the decisions are in
[`implementation-plan.md`](./implementation-plan.md). Development prerequisites (Lima, the `LAB` flag,
`openaev.agent-url`): "Disposable labs" in `docs/docs/development/environment-*.md`.

## 10. Out of all three iterations

- **Detection results**: execution is measured; detection needs an EDR or a SIEM in each lab, with its own
  identity (templates with an EDR installed at boot).
- **Billing** and customer-owned cloud accounts.
- **Clouds other than Azure** until the first one works.

## 11. What Airbus CyberRange suggests

Airbus CyberRange is a full cyber range: IT/OT topologies built from a component library, isolated workspaces
per user, and "life generators" that simulate user activity. Its public page mentions no API and no BAS or
EDR integration. Two ideas, for after iteration 3:

- **Lab templates as a catalog** (its hub of ready-made VMs, topologies and scenarios): our "template" field
  could grow into shareable lab templates (OS, number of VMs, EDR, network).
- **CyberRange as one more provider**: if it exposes an API to start and stop an environment, a customer who
  owns one could run OpenAEV tests in it. Needs a partnership or their API documentation.

## 12. Open questions

**Iteration 1**

1. **Multipass on Windows**: which address does a VM use to reach the backend, and is it stable across
   reboots of the host?
2. **Dependency condition**: can inject 2 start on the success of an asynchronous inject, or does the demo
   need a fixed delay?
3. **Endpoints after destroy**: keep them forever (results stay), archive them, or delete them after a
   retention period and lose the per-endpoint results?
4. **Dry run naming and scope**: keep "dry run" (already the autonomous engine's plan mode, which does not
   execute) or say "lab run"? Which views must leave lab runs out by default?

**Iteration 2**

5. **First provider a container can reach**: Azure (iteration 3) or an on-premise hypervisor (Proxmox,
   vSphere)? Which do customers ask for?
6. **Where the injector lives**: `OpenAEV-Platform/injectors` like the others, with its catalog entry?

**Iteration 3**

7. **Platform reachability**: how cloud lab VMs reach an on-premise platform (private link, VPN, tunnel).
8. **Product**: in SaaS, who pays for the VMs? Does the customer bring a cloud account, or is it a Filigran
   service with a quota?
9. **GOAD snapshots**: do they contain the OpenAEV agent? Can they be copied out of the demo tenant?
10. **Lab infrastructure code**: can the Agent Lab's Terraform and Ansible, and the v3 additions to GOAD,
   move to a Git repository the team can reuse?
