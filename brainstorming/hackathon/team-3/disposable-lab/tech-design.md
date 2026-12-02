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
| **Who creates the VMs** | A built-in injector in `openaev-api` | The "Disposable lab" injector, a container from the catalog, deployed by XTM Composer | The same injector, with cloud providers |
| **Where the VMs run** | The developer's machine: Lima (macOS, Linux hosts), Multipass (Windows hosts) | The machine where XTM Composer runs the injector container | A cloud account (Azure first), in an isolated network per lab |
| **Guest OS** | Linux (Ubuntu 24.04) | Linux | Linux, Windows; GOAD-Light (AD) from the v3 golden snapshots |
| **Cloud credentials in the platform** | None needed | None: the injector's configuration, held by XTM Composer | None |
| **Entry point** | Two injects in a scenario: "Create lab", "Destroy lab" | Same | Same, then a "Test in a lab" button on atomic testings |
| **Quota and TTL** | Maximum lab VMs on the machine (configuration) | Per injector instance | Per user and per tenant, TTL, budget |
| **Marked as a dry run** (§5.7) | Tags `dry-run` and `lab`, set by "Create lab" | Same | A first-class flag, excluded from dashboards and coverage, with a targeting guard |

**Why an injector**: a lab step becomes an inject, so a scenario chains *create the lab → run the test →
destroy the lab* with the existing inject dependencies, and the results land where they always do. The
**contract** (the fields of the "Create lab" and "Destroy lab" forms) stays the same across the three
iterations: only the code that executes it moves, from the platform (1) to a catalog container (2), and
gains providers (3).

## 3. The loop

| Step | What happens | Exists today? |
|---|---|---|
| 1. Start the VMs | Create N Linux VMs on the developer's machine | No: new, the injector's provider (§5.4) |
| 2. Install and register the agent | Run the platform's Linux service installer in each VM | Yes: `/agent/installer/openaev/linux/service` (tested from a Lima VM) |
| 3. Target the lab | An asset group that holds exactly the lab's endpoints | Yes: dynamic asset groups (`asset_hostname starts_with`, `asset_tags`) |
| 4. Run the test, give results | A test inject targets the asset group | Yes: scenario injects, results, expectations |
| 5. Clean up | Delete the VMs, keep the results | Half: VM deletion is new; never delete the endpoints (§5.6) |
| 6. Quota | Limit the number of lab VMs | No: a configuration value checked by "Create lab" |

## 4. Where the VMs run (iteration 1)

| Developer's OS | Provider | Create | Run a command inside | Delete | Ready in |
|---|---|---|---|---|---|
| macOS (Apple silicon), Linux | **Lima** | `limactl start --name=lab-<lab>-<n> --tty=false template:ubuntu-24.04` | `limactl shell --workdir / <vm> sudo sh` | `limactl delete --force <vm>` | 1–2 min (verified on an M4) |
| Windows | **Multipass** | `multipass launch 24.04 --name lab-<lab>-<n>` | `multipass exec <vm> -- sudo sh` | `multipass delete --purge <vm>` | 1–2 min (to check on day 0) |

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

```mermaid
flowchart LR
    subgraph DEV["Developer's machine"]
        subgraph BACK["Backend (dev mode)"]
            INJ["Built-in injector<br/>'Disposable lab'"]
            PROV["LabProvider<br/>Lima | Multipass"]
            INJ --> PROV
        end
        PROV -- "limactl / multipass" --> VMS["Lab VMs<br/>lab-demo-1, lab-demo-2"]
        VMS -- "register, heartbeat, jobs<br/>(host.lima.internal:8080)" --> BACK
    end
    SC["Scenario:<br/>1. Create lab<br/>2. Test inject on 'Lab demo'<br/>3. Destroy lab"] --> INJ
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

### 5.3 The injector

A built-in injector like `injectors/ovh/` (contract + executor) and `integration/impl/injectors/ovh/`
(integration, factory, configuration):

- **Contracts**, with no target, like the Manual injector:
  - **Create lab**: lab name (`demo`), number of VMs (1–3), template (`ubuntu-24.04` only in the POC).
  - **Destroy lab**: lab name.
- **Behind the `LAB` feature flag** (`PreviewFeature.LAB`, off by default, like `CATALOG`), the only switch:
  while it is off, no provider check at startup, no lab run, the new routes answer 404 and the front shows
  today's screens (implementation plan, Chunk 1b).
- **Configuration** (`application.properties`): `openaev.lab.provider=lima|multipass`, `openaev.lab.max-vms=3`.
  The backend's URL as the VMs see it is the existing `openaev.agent-url` (§4): the injector refuses to
  start a lab when it is unset or `localhost`.
- **Never enabled outside dev mode**: the executor runs commands on the backend's host. It is a POC switch,
  not a shipped feature.

**Create lab** execution:

1. Check the quota: lab VMs already running (the provider lists `lab-*`) + the new ones ≤ `max-vms`, else
   an error trace.
2. Create or reuse the **dynamic asset group** `Lab <name>`, rule:
   `asset_hostname starts_with "lab-<name>-"` **and** `asset_tags not contains "lab-destroyed"`. The new
   endpoints join it when they register; endpoints of a previous run of the same lab are tagged
   `lab-destroyed` (§5.6) and drop out.
3. Return `new ExecutionProcess(true)`: the inject goes to `PENDING` (`InjectStatusService.fromExecution`),
   and the provisioning runs on a background thread. Creating VMs takes minutes: never inside a transaction
   or on the execution thread.
4. In the background: create the VMs in parallel, set each hostname to the VM name (`lab-demo-1`: Lima's
   default is `lima-lab-demo-1`), run the agent installer in each.
5. Wait until the asset group holds N endpoints with an active agent (timeout 10 min).
6. Finish the inject the way an external injector does, through the execution callback (the service behind
   `POST /api/injects/execution/callback/{injectId}`): a success trace listing the endpoints, or an error
   trace on timeout.

**Destroy lab** execution: tag the lab's endpoints `lab-destroyed` (`PUT /api/assets/bulk`,
`asset_tags_to_add`), then delete the VMs with the provider.

### 5.4 The provider

One Java interface, two implementations calling the CLI with `ProcessBuilder`:

```java
interface LabProvider {
  void create(List<String> vmNames);           // in parallel, from the cloud image
  void run(String vmName, String shellScript); // as root
  void delete(List<String> vmNames);
  List<String> list(String prefix);            // running lab VMs, for the quota and the cleanup
}
```

`LimaLabProvider` and `MultipassLabProvider`. The same four operations move to the catalog injector in
iteration 2 (§6), and cloud providers implement them in iteration 3 (§7).

### 5.5 The scenario

The PO builds it once; it is the demo:

| # | Inject | Starts | Target |
|---|---|---|---|
| 1 | Create lab `demo`, 2 VMs | T+0 | none |
| 2 | The test: a command line inject (executor `sh`) | after inject 1 succeeds | asset group `Lab demo` |
| 3 | Destroy lab `demo` | after inject 2 | none |

The asset group must exist when the scenario is built: run "Create lab" once, or create the group by hand
with the same rule. Its membership is evaluated when inject 2 runs, so it holds the endpoints of the current
run. Which dependency condition fits an asynchronous inject that goes `PENDING` then `SUCCESS` is to check on
day 1 (otherwise: a delay of 5 minutes).

### 5.6 Never delete the lab's endpoints

`injects_assets`, `injects_expectations`, the expectation traces and `agents` reference `assets` with
`ON DELETE CASCADE`: deleting the endpoints erases the test's results. "Destroy lab" tags them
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
- **How**: in the same transaction as the tag, the injector loads the agents of the lab's endpoints and sets
  their status, as the job does (`agentRepository.saveAll`), without the job's "coverage gap" audit event:
  the agent was removed on purpose.
- **If a VM comes back** and registers to the same endpoint, its registration sets the agent `ACTIVE` again
  (`EndpointService.register`).
- **No API sets an agent's status today**: the demo script writes it in the dev database. Iteration 3 needs
  one, since a cloud provider deletes VMs outside the platform too.

### 5.7 Mark every lab run as a dry run

A test run in a lab is a **rehearsal**: it says whether the payload executes and does what it should, not
how the organization's real machines are protected. Its results must never be read as real results.

**What goes wrong without a mark**:

- dashboards, security coverage and the MITRE ATT&CK matrix count the lab run as if it had been played on
  the real fleet: a payload that succeeded on a bare lab VM shows up as a gap;
- the lab endpoints appear in the asset inventory next to production machines, and findings produced on
  them (output parsers) look like findings on real assets;
- nobody can tell afterwards which simulations were rehearsals.

**Iteration 1: tags, set automatically by "Create lab"** (no schema change):

| What | Tag | Set when |
|---|---|---|
| The simulation that contains the "Create lab" inject | `dry-run` | "Create lab" starts |
| Each lab endpoint | `lab` (then `lab-destroyed`, §5.6) | Its agent registers, before the test inject runs |
| The asset group `Lab <name>` | `lab` | Created by "Create lab" |

With these tags, a user can filter lab runs out of a custom dashboard, the simulations list and the
endpoints list, and the results of a lab run stay attached to endpoints tagged `lab`. The demo shows the
simulation and the endpoints carrying their tags.

**Later (iteration 3): a first-class flag** instead of tags, which a user can remove by mistake:

- a dry-run flag on the simulation or atomic testing, set by the platform when its targets are lab endpoints,
  and shown as a badge;
- dry runs **excluded by default** from dashboards, security coverage, the MITRE matrix and findings, with a
  filter to show them;
- a **guard**: a dry run refuses targets that are not lab endpoints, so an untrusted payload tested "in the
  lab" can never reach a real machine by a targeting mistake.

**Naming**: "dry run" already has a meaning in the platform: the autonomous engine's plan mode
(`AutonomousRunStatus`, `AutonomousRunService`) designs an attack path **without executing** it. A lab run
does execute, on disposable machines. To settle with the PO (§12): keep "dry run" or say "lab run".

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
| Code | Java, `openaev-api/…/injectors/lab/` | Python with `pyoaev`, in the `OpenAEV-Platform/injectors` repository (where the other injectors live), image `openaev/injector-disposable-lab` |
| Contracts | Declared by the built-in contractor | **Same fields**, declared by the injector when it registers |
| Configuration | `application.properties` | The catalog entry's `config_schema`: provider, provider credentials (secret), the platform URL the VMs use, maximum VMs |
| Execution | Background thread in the backend | The injector's process: same steps as §5.3 (quota, asset group, create, install, wait, callback) |
| Platform calls | Java services | The public API with the injector's token: asset groups, `PUT /api/assets/bulk`, execution callback |
| Built-in injector | Behind the `LAB` flag, dev only | **Removed** from `openaev-api` |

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

## 8. The end-to-end demo (iteration 1, 5 minutes)

**Setup**: backend in dev mode on the Mac with `openaev.enabled-dev-features=LAB` and the Lima provider, Ubuntu image
already cached, the scenario of §5.5 ready, `max-vms=3`.

1. **The pitch** (30 s): "I wrote a new test. I don't want to run it on a real machine, and the shared lab
   is busy."
2. **Launch the scenario** (30 s) as a simulation.
3. **Watch the lab come up** (1–2 min): "Create lab" is pending; Assets > Endpoints shows `lab-demo-1` and
   `lab-demo-2` appear; the asset group `Lab demo` fills up; in a terminal, `limactl list` shows the VMs.
4. **The test runs** (1 min): inject 2 starts by itself; its results show one execution per lab endpoint.
   The simulation carries the tag `dry-run` and the endpoints the tag `lab` (§5.7).
5. **Destroy** (30 s): inject 3 runs; `limactl list` is empty; the results are still there and the endpoints
   are tagged `lab-destroyed`.
6. **Quota** (30 s): a "Create lab" with 4 VMs fails with a clear error trace.
7. **Stretch**: the same scenario on a Windows laptop with Multipass.
8. **Closing slide**: iterations 2 and 3 (§6, §7).

Record a video of the full run on day 2 morning as a fallback.

## 9. Delivery plan (iteration 1)

| When | Dev A (provider) | Dev B (injector) | PO |
|---|---|---|---|
| **Day 0** | Lima and Multipass installed; check the VM → host URL on Multipass; Ubuntu images cached | Branch; read `injectors/ovh/` and the integration framework | Who runs Windows; the test inject for the demo |
| **Day 1 AM** | `LabProvider`, `LimaLabProvider`: create, run, delete, list | Contracts "Create lab" and "Destroy lab", configuration, integration | Scenario of §5.5, by hand first |
| **Day 1 PM** | Agent install with the platform's installer, hostname, parallel creation | Async execution, asset group, wait for agents, callback | First run of the scenario |
| **Day 2 AM** | `MultipassLabProvider` | Destroy (tag + delete), quota, dry-run tags (§5.7), tests | Rehearsal, fallback video |
| **Day 2 PM** | Freeze at 14:00, fixes only | Fixes | Demo |

**Safety net**: [`demo/lab.sh`](./demo/README.md) runs the same loop step by step from the command line with
the existing API. If the injector is not ready, the demo uses it.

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
