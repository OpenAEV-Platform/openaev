# Disposable lab — Brainstorming and Technical Design

**Hackathon 2026, team 3** — 2 days, 2 developers, 1 PO.

**Source idea**: [Disposable lab](https://app.notion.com/p/filigran/Disposable-lab-40d8fce17f2a8102892ec9d78d0e575b)
(Notion). *Start 2 or 3 VMs with an agent, run the test, then delete everything. Demo: test a new scenario
without touching any real machine.*

> **Scope, in one line**: in **dev mode**, the backend creates and destroys **Linux VMs** on the developer's
> machine with **Lima**, installs the OpenAEV agent, optionally provisions a vulnerable target in the VM from a
> marketplace template, and runs an atomic testing on them in three modes (real assets, existing lab VMs, or
> disposable dry-run VMs). The provider abstraction (`LabProvider`) and the target catalog are built to grow
> into UI-managed collectors (iteration 2) and more providers (cloud).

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
activity). See §9.

---

## 1. The problem

To test an atomic testing or a scenario today, a user targets real endpoints:

- **Production machines**: a new or untrusted payload can break them. The Agent Lab lost its `debian12` VM
  to an `rm -rf /` inject sent from a demo platform.
- **A shared lab** (Vulnerable Lab v3): every user runs on the same machines, leftovers stay until the
  nightly reset, and two people testing at the same time pollute each other's results.

What the user wants: **a clean, private set of machines, ready in minutes, gone after the test** — and, to make
a test worth running, **a deliberately vulnerable target** to run it against.

## 2. Scope: three iterations

The feature is layered in three iterations. **Iteration 1** and the hardcoded part of **iteration 3** are built
in the hackathon; **iteration 2** (the Integrations pages) is the marketplace vision, shown as a mock for the
demo.

| | **Iteration 1 — VM management (dev)** | **Iteration 2 — Integrations & marketplace** | **Iteration 3 — Target provisioning** |
|---|---|---|---|
| **Goal** | Create a lab VM on the dev machine and install the OpenAEV agent | An Integrations page with two new collector families: **VM management** (*where* VMs run) and **VM marketplace** (*what* target to provision) | Provision a vulnerable target inside the VM from a marketplace template |
| **Provider** | **Lima** (macOS/Linux dev), `LimaLabProvider` | VM-management collectors: Lima (dev), AWS, Azure, GCP | unchanged |
| **What it does** | create VM from the cloud image, install the agent, register the endpoint, delete | configure and deploy providers and the target catalog from the UI | `docker compose up` a Vulhub environment in the VM, pinned to a commit |
| **Status** | **Built** (Lima, `io.openaev.lab`) | **Not built** — the collector pages are a mock/slide | **Built but hardcoded** (PR #10207): one Vulhub template in `LabTemplateCatalog`; to be extended to a collector-fed catalog |
| **Switched on by** | the `LAB` feature flag, dev only | the flag + deployed collector instances | the flag |

Three **run modes** are shared across the iterations, and set on the atomic testing launch dialog:
`REAL_ASSETS` (today's behaviour, no lab), `LAB_VMS` (run on an existing lab VM), `DISPOSABLE_VMS` (the dry
run: a VM created for the run and destroyed after).

**Why a launch choice, not injects** (changed from the first design, where "Create lab" and "Destroy lab" were
injects of a scenario): the user story starts from the launch of an atomic testing, and a copy keeps the
original's targets intact. The `LabProvider` contract stays across the three iterations: only its
implementation moves, from the platform (1) to UI-managed collectors (2), and gains more providers and
richer templates (3).

## 3. Design (iteration 1)

The feature splits into **two flows** that share the provider and the data:

1. **The VM lifecycle** (`LabVmService` + `LabTemplateCatalog`): install a lab VM from the marketplace —
   create, *provision the target*, install the agent — tracked as a `LabVmInstall`. This is where iteration 3
   provisioning lives.
2. **The lab run** (`LabRun` + `LabRunService` + `LabRunJob`): run an atomic testing's copy on lab VMs
   (`LAB_VMS`) or on disposable VMs created for the run (`DISPOSABLE_VMS`).

Both go through the same `LabProvider` (iteration 1) and will share the VM-management collectors (iteration 2).

### 3.1 Two flows at a glance

```mermaid
flowchart LR
    subgraph DEV["Developer's machine"]
        subgraph BACK["Backend (dev mode, LAB flag on)"]
            VMAPI["LabVmInstallApi"]
            VMSVC["LabVmService<br/>(in-memory installs)"]
            CAT["LabTemplateCatalog<br/>(hardcoded Vulhub)"]
            RUNAPI["LabRunApi<br/>lab-vms · lab-runs · lab-run"]
            RUNSVC["LabRunService<br/>(lab_runs)"]
            JOB["LabRunJob<br/>every 30 s"]
            PROV["LabProvider<br/>LimaLabProvider"]
            VMAPI --> VMSVC --> CAT
            VMSVC --> PROV
            RUNAPI --> RUNSVC
            JOB --> RUNSVC
            JOB --> PROV
        end
        PROV -- "limactl (lima-vm.sh)" --> VMS["Lab VMs<br/>+ provisioned target"]
        VMS -- "register, heartbeat, jobs<br/>(host.lima.internal:8080)" --> BACK
    end
    VMPAGE["VMs > Available:<br/>install from marketplace"] --> VMAPI
    LAUNCH["AT launch dialog:<br/>real assets / lab VMs / dry run"] --> RUNAPI
```

### 3.2 Data model

One new tenant-scoped entity, **`LabRun`** (tables `lab_runs` and `lab_runs_assets`). The VM lifecycle
(`LabVmInstall`) is held **in memory** by `LabVmService` for the hackathon — it is a mockup backed by the
provider, not persisted. Nothing changes on `injects`, `assets` or `agents`: an atomic testing runs on its
real assets unless a lab run points at it.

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
    class LabVmInstall {
        <<in-memory record>>
        String name
        LabVmInstallStatus status
        LabVmDetails details
        String endpointId
    }
    class Inject {
        User launchedBy
    }
    class Endpoint {
        String hostname
    }
    LabRun --> "1" Tenant : tenant_id
    LabRun --> "0..1" Inject : lab_run_inject, the copy that runs
    LabRun --> "*" Asset : lab_runs_assets, the lab endpoints
    LabRun ..> LabRunMode
    LabRun ..> LabRunStatus
    LabVmInstall ..> LabVmInstallStatus
    Asset <|-- Endpoint
    Asset --> "*" Agent : ACTIVE, INACTIVE once destroyed
    Asset --> "*" Tag : lab, lab-destroyed
```

`LabRunStatus.OPEN = {CREATING, INSTALLING, WAITING_AGENTS, RUNNING, DESTROYING}` are the steps of a run that
still holds its VMs: they count in the quota and lock their lab VMs (one run per lab VM). `LabVmInstallStatus`
is the VM-lifecycle counterpart: `CREATING → PROVISIONING → INSTALLING → WAITING_AGENT → READY`, or `FAILED`.

How a `LabRun` moves through those states — and how it is linked to the atomic testing's launch — is the
sequence in §3.3.

### 3.3 Running the test: `LabRunService` + `LabRunJob`

The run executes a **copy** of the atomic testing, so the original keeps its real-asset targets. The copy is
titled `[lab] …` (`LAB_VMS`) or `[dry-run] …` (`DISPOSABLE_VMS`) and launched by the user.

```mermaid
classDiagram
    direction LR
    class LabRunApi {
        <<@RestController, @RequirePreviewFeature(LAB)>>
        +labVms(atomicTestingId)
        +createRun(atomicTestingId, input)
        +labRun(atomicTestingId)
    }
    class LabRunService {
        <<@Service>>
        +findLabVmChoice(ctx, atId) LabVmChoice
        +createRun(ctx, atId, mode, labAssetIds, relaunch) LabRun
        +findOpenRuns() List~LabRun~
        +nameVms(tenant, runId, providerPlatforms)
        +moveTo(tenant, runId, status)
        +startWhenAgentsRegistered(tenant, runId)
        +finishWhenCopyEnded(tenant, runId)
    }
    class LabRunJob {
        <<Job — every 30 s>>
        +execute(ctx)
        -advance(OpenRun)
    }
    class InjectService {
        +queueOnAssets(injectId, assets)
    }
    class LabAgentService {
        +installer, tags, releaseLabVm
    }
    class LabProvider
    class LabRun {
        <<TenantBase>>
        mode · status · inject(copy) · vms · assets
    }
    LabRunApi --> LabRunService
    LabRunJob --> LabRunService
    LabRunJob --> LabProvider
    LabRunJob --> LabAgentService
    LabRunService --> InjectService : copy + queueOnAssets
    LabRunService --> LabRun
    LabRun --> "0..1" Inject : lab_run_inject
```

`LabRunJob.advance()` switches on the run status; the provider calls (seconds to minutes) run **outside** the
short tenant-scoped transactions of `LabRunService`:

| Status | Step | Next |
|---|---|---|
| `CREATING` | check machine, `agent-url`, quota; name one VM per payload platform; `create` the VMs | `INSTALLING` |
| `INSTALLING` | `installAgent` in each VM (tenant agent service-account token) | `WAITING_AGENTS` |
| `WAITING_AGENTS` | once every VM's agent is active: tag `lab`, link to the run, `queueOnAssets` the copy. 10-min timeout | `RUNNING` |
| `RUNNING` | wait for the copy to end. 30-min timeout. A `LAB_VMS` run jumps here → `DONE` | `DESTROYING` |
| `DESTROYING` | tag `lab-destroyed`, agents `INACTIVE` (§3.5), `delete` the VMs | `DONE` / `FAILED` |

**Sequence — launch an atomic testing as a disposable dry run (built):**

```mermaid
sequenceDiagram
    actor User
    participant UI as AT launch dialog
    participant API as LabRunApi
    participant SVC as LabRunService
    participant JOB as LabRunJob (30 s)
    participant INJ as InjectService
    participant PROV as LabProvider
    User->>UI: Launch → Disposable dry-run VM
    UI->>API: POST lab-runs { DISPOSABLE_VMS }
    API->>SVC: createRun(...)
    SVC->>INJ: copy AT ("[dry-run] …", launchedBy = user)
    SVC-->>API: LabRun(CREATING)
    loop every 30 s, per open run
        JOB->>SVC: findOpenRuns()
        alt CREATING
            JOB->>PROV: create(vms)
            JOB->>SVC: moveTo(INSTALLING)
        else INSTALLING
            JOB->>PROV: installAgent(vm, installer)
            JOB->>SVC: moveTo(WAITING_AGENTS)
        else WAITING_AGENTS
            JOB->>SVC: startWhenAgentsRegistered() → queueOnAssets → RUNNING
        else RUNNING
            JOB->>SVC: finishWhenCopyEnded() → DESTROYING
        else DESTROYING
            JOB->>PROV: delete(vm)
            JOB->>SVC: moveTo(DONE)
        end
    end
```

**Link to the current AT launch.** `REAL_ASSETS` still calls the unchanged `launch`/`relaunch` of
`AtomicTestingApi`. `LAB_VMS` and `DISPOSABLE_VMS` go through `LabRunApi`: a `LabRun` points at the AT copy
(`lab_run_inject`). `LAB_VMS` queues the copy immediately on the picked lab VMs (`RUNNING → DONE`, no VM
lifecycle); `DISPOSABLE_VMS` runs the full job lifecycle above.

> **Extending to scenarios / simulations.** Today a `LabRun` binds to **one** `Inject` (an atomic testing
> copy). For a scenario or a simulation, the run would own the lab (its VMs and endpoints) and bind to a **set**
> of injects — a simulation's injects — rather than a single copy. The VM lifecycle (create → install →
> wait-agents → … → destroy) is unchanged; what changes is *what is queued* on the lab endpoints and *when the
> run ends* (all injects ended, not one copy). A dedicated `Lab` entity holding the status timeline is the
> likely home (§5; open questions, §10).

### 3.4 Agent identity: never clone a lab VM

When the OpenAEV agent starts it computes a machine ID and sends it on register and every heartbeat;
`EndpointService.register` uses it to find the endpoint. On **Linux the ID is `/etc/machine-id` only**, written
at first boot and kept on disk. Two VMs **cloned** from one image (or from a golden snapshot taken after first
boot) share it — even if the agent is installed after cloning — so the platform sees **one** endpoint: the
hostname flips each heartbeat, the asset group never fills, and the test runs on only one VM.

| VM | Made with | machine-id |
|---|---|---|
| vm1 | `limactl create` | `a955c396…` |
| vm2 | `limactl clone vm1` | `a955c396…` (same — vm1 and vm2 became one endpoint) |
| vm3 | `limactl create` | `9b3c3d27…` (new) |

**Rules for every provider**: create each VM from the cloud image, never clone a booted VM; never bake the
agent into an image (install it after boot); if a later provider clones a prepared image for speed, empty
`/etc/machine-id` in that image first. Windows/cloud VMs from marketplace images get a fresh SMBIOS UUID, so
they are safe. The known-MAC matching rule does not hit the POC: new VMs get new MACs.

### 3.5 Never delete the lab's endpoints

`injects_assets`, expectations, their traces and `agents` reference `assets` with `ON DELETE CASCADE`:
deleting the endpoints erases the test's results. The destroy step therefore **keeps** the endpoints, tags
them `lab-destroyed`, and sets their agents `INACTIVE` in the same transaction
(`AgentService.deactivateAgentsOfAssets`).

Why inactive: `agent_status` is stored, not computed; otherwise a destroyed lab shows active agents for up to
an hour and an inject that still targets them waits for an implant that never runs. An inactive agent is
skipped with a terminal `AGENT_INACTIVE` trace, so the test does not hang. If a VM comes back and re-registers,
its registration sets the agent `ACTIVE` again. Reusing `INACTIVE` avoids a new status (and its migration,
front, ES mapping and health counts).

### 3.6 Mark every lab run as a dry run

A lab run is a **rehearsal**: its results must never be read as real coverage.

| What | Mark | Set when |
|---|---|---|
| The copy that runs | title `[dry-run] …` (`[lab] …` on lab VMs); "Dry run" under its title with a spinner until it has executed; a `LabRun` points at it | the run is created |
| Each lab endpoint | tag `lab` (then `lab-destroyed`, §3.5) | its agent registers, before the copy is queued |

The original atomic testing is never run, so its results stay those of real assets. **Later (a first-class
flag)**: a dry-run flag set by the platform when the targets are lab endpoints, dry runs excluded by default
from dashboards / coverage / the MITRE matrix / findings, and a **guard** that refuses non-lab targets so an
untrusted payload tested "in the lab" can never reach a real machine.

**Naming** (implementation-plan decision 1): "dry run" = a run on disposable VMs; a run on lab VMs is a "lab
run". (The autonomous engine's plan mode also says "dry run" for a path designed *without* executing — a lab
dry run does execute, on disposable machines.)

## 4. Design (iteration 2) - the VM page, Lab Collectors and VM Managers (XTM Composer catalog)

**Goal**: lab VMs become something a user browses and manages, not only something a dry run creates and
destroys. The user looks through a catalog of **images** of vulnerable machines, deploys one on the
**provider** of their choice, and finds it afterwards among their **active VMs**. The platform knows no single
provider and no single source of images: both come from collectors that an admin deploys from the catalog,
like any other integration.

> **Replaces the first draft of this section**: a "Disposable lab" injector, a container that XTM Composer
> runs and that `LabRunJob` calls. That design is dropped. A lab run (§3.3) still goes through `LabProvider`;
> what this section adds is **where the images come from** and **where the VMs live between runs**.

### 4.1 The big picture

```mermaid
flowchart LR
    subgraph SRC["Image sources"]
        S["Vulhub, GOAD, Ludus,<br/>Metasploitable, OWASP, VulnHub"]
    end
    subgraph COMP["XTM Composer: 2 new types of collector"]
        LC["Lab Marketplace Collectors<br/>one per source<br/>e.g. VulnHub (n images)..."]
        VMM["VM Managers<br/>one per provider<br/>e.g. Azure VM Manager, AWS..."]
    end
    subgraph PLAT["OAEV Platform"]
        CAT[("Image catalog")]
        PAGE["Assets > VMs<br/>Available / Active"]
        EP["Lab endpoints<br/>tagged lab, with their agent"]
    end
    subgraph PROV["Providers"]
        P["Lima, Filigran,<br/>Azure, GCP, AWS"]
    end
    S -- "read" --> LC
    LC -- "report preconfigured images" --> CAT
    CAT -- "feeds" --> PAGE
    PAGE -- "Install on a provider" --> VMM
    VMM -- "create, provision,<br/>install the agent" --> P
    P -- "VM runs the agent" --> EP
    EP -- "lists" --> PAGE
```

Two collector families, one page, two tabs:

| | **Lab Collector** | **VM Manager** |
|---|---|---|
| **Role** | Fills **Available**: reports ready-to-attack images | Fills **Active**: creates and removes the VMs on a provider |
| **Answers** | *What can I deploy?* | *Where does it run, and how?* |
| **Catalog use case** | `VM marketplace` | `VM management` |
| **One per** | Image source | Provider |
| **In the catalog today** (mockup) | Vulhub, GOAD, Ludus, Metasploitable, OWASP, VulnHub | Lima, Filigran, Azure, GCP, AWS |
| **Talks to the platform by** | Reporting images to the catalog | Receiving create and delete requests, reporting the state of each VM |
| **Deployed** | From the connector catalog, run by XTM Composer, like every collector | Same; the Lima one runs next to the developer's machine (§4.5) |

### 4.2 The VM page: Assets > VMs

One page, two tabs, built on the marketplace components that Threat Arsenal and the scenario catalog already
use (hero, facet sidebar, cards grouped by category, list or grid view).

| | **Available** (`/admin/vms/available`) | **Active** (`/admin/vms`) |
|---|---|---|
| **Question** | What can I deploy? | What do I have, and where does it run? |
| **Content** | The images of the catalog, one card each | The VMs of the tenant, one card per deployment |
| **Fed by** | The Lab Collectors (§4.3) | An **Install** on a provider, through a VM Manager (§4.4) |
| **Card** | Category, author, description, platforms, number of VMs, source, CVEs | The same, plus the **provider** and a **status** chip |
| **Action** | **Install**. Disabled, with a tooltip, when the image needs more VMs than the quota has left | **Remove** (disabled while the VM is being installed) |
| **Facets** | Category, Platform | Category, Platform, **Provider** |
| **Hero counters** | Images available | Lab VMs in use, out of the quota |

An image can be installed several times: it stays in Available after an install, and each deployment is its own
card in Active.

```mermaid
flowchart LR
    AV["Available<br/>an image of the catalog"] -- "Install: name, provider, tags" --> ACT["Active<br/>Installing…"]
    ACT -- "agent registered" --> RUN["Active<br/>Installed"]
    ACT -- "a step failed" --> FAIL["Active<br/>Failed, the VM is deleted"]
    RUN -- "Remove" --> GONE["VM deleted<br/>endpoint kept, tagged lab-destroyed"]
    RUN -. "target of a lab run" .-> LAUNCH["Launch dialog of an atomic testing<br/>Run on lab VMs, §3.3"]
```

The Active VMs **are** the lab endpoints of §3: endpoints tagged `lab`, with an active agent. This is what the
"Run on lab VMs" choice of the launch dialog lists, so a VM installed from the page can be targeted by an atomic
testing with no other step.

### 4.3 Available: images reported by Lab Collectors

A **Lab Collector** reads one source of vulnerable environments and reports each of them to the platform as an
**image**: a blank VM plus everything that turns it into the target the card describes. "Preconfigured" means
the user installs a card, not a procedure: nothing is left to set up by hand before an attack runs.

```mermaid
sequenceDiagram
    participant SRC as Source (Vulhub, GOAD…)
    participant LC as Lab Collector
    participant PLAT as Platform
    actor U as User
    LC->>SRC: read the environments (on a schedule)
    LC->>LC: one preconfigured image per environment
    LC->>PLAT: report the images (upsert on source + id)
    U->>PLAT: open Available, search, filter
    PLAT-->>U: the cards of every deployed Lab Collector
```

**What a Lab Collector reports for one image**:

| Field | Meaning | Example |
|---|---|---|
| `id` | Stable, unique within its source | `vulhub-wordpress-wp2shell` |
| `name`, `author`, `description` | The card's text | WordPress wp2shell pre-auth admin creation, by Vulhub |
| `category` | `Active Directory`, `Web application`, `CVE lab` or `Network services` | `CVE lab` |
| `platforms` | The guest OS of its VMs: `Linux`, `Windows` | `Linux` |
| `vms` | VMs the image needs: what the **quota** counts | `1` (GOAD: `5`) |
| `source`, `sourceUrl` | Where it comes from | Vulhub, link to its folder |
| `cves`, `tags` | What it is vulnerable to | `CVE-2026-63030`, `OWASP Top 10` |
| **recipe** | The setup that turns the blank VM into the target, and says when it is ready | Vulhub folder pinned to a commit, `docker compose up`, ready when port `8080` answers |

**Rules**:

- **A client never sends a script.** An install names an image by its `id`; the recipe is read from the catalog
  and run by the platform. Today the recipe lives in the platform (`LabTemplateCatalog`: one Vulhub entry, pinned
  to a commit so an install always provisions the same code). In iteration 2 it comes with the image, and is as
  trusted as the Lab Collector an admin chose to deploy.
- **Ready means the target answers.** The recipe ends by waiting for the target (its ready port), so a card is
  not **Installed** until the machine can actually be attacked.
- **Reporting is idempotent**: the same image reported twice updates its card, never duplicates it.
- **An image that disappears from its source is withdrawn from Available, not deleted from Active**: the VMs
  already deployed keep working and keep their card.
- **The starter pack** (OpenAEV Vulnerable Lab v3, `preinstalled`) is an image reported by the Filigran
  collector, installed in every tenant.

### 4.4 Active: deploy an image on a provider

The user picks a **provider** in the install dialog (with a name and tags; the `lab` tag is always there and
cannot be removed; the hostname is shown). The platform hands the work to the **VM Manager** of that provider.

```mermaid
sequenceDiagram
    actor U as User
    participant UI as Assets > VMs
    participant PLAT as Platform
    participant VMM as VM Manager
    participant VM as Lab VM
    U->>UI: Install (image, provider, name, tags)
    UI->>PLAT: POST /lab-vm-installs
    PLAT->>PLAT: provider usable? quota left? VMs can reach the platform?
    PLAT-->>UI: 201, CREATING
    PLAT->>VMM: create the VM from the cloud image
    VMM->>VM: boot
    PLAT->>VMM: run the image's recipe
    VMM->>VM: Docker, compose up, wait for the target
    PLAT->>VMM: install the agent
    VMM->>VM: the platform's installer, as root
    VM->>PLAT: the agent registers (hostname = VM name)
    PLAT->>PLAT: the endpoint takes name, description, tags
    loop every few seconds
        UI->>PLAT: GET /lab-vm-installs/{name}
    end
    PLAT-->>UI: READY, the card says Installed
```

The install runs in the background and takes minutes: the card moves to Active at once as **Installing…**, and the
page polls until the agent has registered.

```mermaid
stateDiagram-v2
    [*] --> CREATING: Install
    CREATING --> PROVISIONING: VM created, the image has a recipe
    CREATING --> INSTALLING: VM created, no recipe
    PROVISIONING --> INSTALLING: the target answers
    INSTALLING --> WAITING_AGENT: agent installed
    WAITING_AGENT --> READY: agent registered
    READY --> [*]: Remove
    CREATING --> FAILED
    PROVISIONING --> FAILED
    INSTALLING --> FAILED
    WAITING_AGENT --> FAILED
    FAILED --> [*]: the VM is deleted
```

| Status | Chip on the card | Remove |
|---|---|---|
| `CREATING`, `PROVISIONING`, `INSTALLING`, `WAITING_AGENT` | Installing… | Refused (409) |
| `READY` | Installed | Deletes the VM; its endpoint stays, tagged `lab-destroyed`, its agents `INACTIVE` (§3.5) |
| `FAILED` | Failed, the error in a tooltip | Removes the card; the failed VM is already deleted |

**Providers**: the same image runs on any of them. The provider is a choice made at install time, and a provider
whose VM Manager is not deployed is not offered.

| Provider | VM Manager | VMs run on | Guest OS | Status |
|---|---|---|---|---|
| **Lima** | Lima VM Manager | The developer's machine | Linux (Ubuntu 24.04) | Built, in the backend (`LimaLabProvider`, §3.3) |
| **Filigran** | Filigran VM Manager | Infrastructure hosted by Filigran | Linux, Windows | Planned; the default provider of the page |
| **Azure** | Azure VM Manager | The customer's Azure subscription | Linux, Windows | Iteration 3 (§5) |
| **GCP** | GCP VM Manager | The customer's Google Cloud project | Linux, Windows | Iteration 3 |
| **AWS** | AWS VM Manager | The customer's AWS account | Linux, Windows | Iteration 3 |

**What every VM Manager does**: the operations of `LabProvider` (§3.3), now reached through a connector instead
of a Java class.

| Operation | Does | `LabProvider` |
|---|---|---|
| Availability | Says why it cannot create VMs (tool missing, system not supported), or that it can | `unavailableReason` |
| Platforms | The guest OS it can create | `platforms` |
| Create | VMs **from the cloud image, never cloned** (§3.4); the hostname is the VM name | `create` |
| Provision | Runs the image's recipe as root | `provision` |
| Install the agent | Runs the platform's installer, the only thing the platform runs itself in a VM | `installAgent` |
| Delete | Deletes the VM | `delete` |
| List | The VMs of a name prefix, to sweep the ones a crash left behind | `list` |

> **The one new primitive.** A VM Manager is unlike the other connectors in *direction*: a collector **pushes**
> data into the platform, an injector **consumes** a RabbitMQ queue — both flow toward the platform. A VM
> Manager is called **by** the platform (`create`, `provision`, `delete`, `list`) and must **answer**. That
> platform-initiated request/response to a managed connector is the one mechanism iteration 2 adds on top of
> today's collector/injector machinery; everything else (catalog entry, instance, config, XTM Composer
> lifecycle) is reused as-is.

**The quota counts VMs, not cards**: an image of 5 VMs uses 5, whatever the provider, and the tenant's
installs and open lab runs share it (`openaev.lab.max-vms`).

### 4.5 Packaging: where each collector runs

Both families are `COLLECTOR` entries of the catalog (`catalog-integrators.json`), deployed from Integrations
and run by XTM Composer as containers, as §4.7 describes.

Lima and Multipass create VMs on the machine they run on, so a container started by XTM Composer cannot drive
them (nested virtualization, host sockets). A VM Manager therefore depends on how the provider is reached:

| VM Manager | Reaches its provider through | Runs as |
|---|---|---|
| **Lima**, Multipass | The machine's own tools | The Python collector started directly on the developer's machine (`python -m …`), or the backend's built-in provider in dev mode |
| **Azure, GCP, AWS** | The cloud's API, over the network | A container run by XTM Composer |
| **Filigran** | The API of Filigran's hosting | A container run by XTM Composer |
| **Proxmox VE, vSphere** (later) | Their REST API, for customers who keep labs in-house | A container run by XTM Composer |
| **Lab Collectors** (all) | Their source's public API or repository | A container run by XTM Composer |

A Lab Collector needs no hypervisor, so it is deployable anywhere on day one; a VM Manager that a container
can reach is what makes the page usable outside dev mode.

### 4.6 What is built, what is a mockup, what is left

| | State | Where |
|---|---|---|
| The two tabs, facets, cards, install dialog, quota | **Built**, behind the `LAB` flag | `openaev-front/.../assets/vms/` |
| Install, follow and remove a VM | **Built**: `POST`, `GET` and `DELETE` `/lab-vm-installs`, creation on its own thread, agent installed, endpoint tagged `lab` | `LabVmInstallApi`, `LabVmService` |
| An image provisioned as a target | **Built for one image** (`vulhub-wordpress-wp2shell`), from a fixed map in the platform | `LabTemplateCatalog` |
| The catalog of images | **Mockup**: hard-coded in the front, searched in the browser | `labVmCatalog.ts` |
| The Active list and its statuses | **Mockup**: kept in the browser's local storage; the backend keeps installs in memory | `useInstalledLabVms.ts`, `LabVmService` |
| The provider chosen in the dialog | **Mockup**: a label, every VM is created with Lima | `labVmEndpoint.ts` |
| Lab Collectors and VM Managers | **Mockup**: listed in Integrations as deployed and running, with no detail page | `lab-connectors.ts` |
| The quota | Two values to align: 10 in the front, `openaev.lab.max-vms=3` in the backend | |

What turns the mockup into the design above, in order:

| # | Step | Needs |
|---|---|---|
| 1 | **Image catalog in the backend**: a table, a search endpoint with `SearchPaginationInput`, Available reads it | |
| 2 | **Reporting API and first Lab Collector** (Vulhub), with `pyoaev`; the recipe leaves `LabTemplateCatalog` for the image | 1 |
| 3 | **Active read from the backend**: installs persisted, VMs listed from the `lab` endpoints, not from local storage | |
| 4 | **Provider routing**: the install goes to the VM Manager of the chosen provider; a provider with no VM Manager is not offered | 3 |
| 5 | **Lima VM Manager** as a connector, run on the developer's machine | 4 |
| 6 | **A VM Manager a container can reach** (Azure first, §5): the page works outside dev mode | 4 |
| 7 | **Packaging**: collector entries in `catalog-integrators.json` with their `config_schema`, deployed by XTM Composer | 2, 6 |

### 4.7 How the catalog and XTM Composer work today

- **The catalog** is a manifest shipped with the platform
  (`openaev-api/src/main/resources/catalog/catalog-integrators.json`, 48 entries on 2026-12-01: 32 collectors,
  16 injectors), loaded at startup (`CatalogConnectorIngestionRunner` → `CatalogConnectorIngestionService`) or
  synchronized from an uploaded manifest (`CatalogSyncApi`). Each `contract` entry gives a `container_image`, a
  `container_type` (`ConnectorType`: `COLLECTOR`, `INJECTOR`, `EXECUTOR`, `SECRETS_PROVIDER`),
  `manager_supported`, and a `config_schema` (JSON Schema of the configuration form); each schema property
  becomes a `CatalogConnectorConfiguration` row (type, format, enum, required, `writeOnly`).
- **A connector instance** is one deployment of a catalog entry: `ConnectorInstancePersisted` (table
  `connector_instances`, `TenantBase`), its configuration as `ConnectorInstanceConfiguration` rows (key, a
  `jsonb` value, an `is_encrypted` flag) and a `requested` / `current` status
  (`REQUESTED_STATUS_TYPE{starting,stopping}` / `CURRENT_STATUS_TYPE{started,stopped}`). A field of format
  `password` is encrypted on write by `XtmComposerEncryptionService` (hybrid RSA+AES-GCM against the composer's
  public key); **the platform never decrypts** — it hands the ciphertext to XTM Composer, which holds the
  private key.
- **XTM Composer** is a separate Filigran service. It registers with the platform
  (`POST /api/xtm-composer/register`), polls the instances it manages
  (`GET /api/xtm-composer/{id}/connector-instances`: image, configuration, requested status), runs each one as
  a container, and reports its status, logs and health back (`PUT …/status`, `POST …/logs`,
  `PUT …/health-check`), across all tenants. The front gates its deploy buttons on
  `GET /api/xtm-composer/reachable` and renders the config form with `ConnectorInstanceForm.tsx`
  (react-hook-form + zod, from the `CatalogConnectorConfiguration` rows).
- **A collector** is what the Lab Collectors and VM Managers are: it authenticates with its own token
  (`OPENAEV_TOKEN`) and talks to the platform's API, as the 32 existing ones do (on a `COLLECTOR_PERIOD`
  schedule, `POST /api/collectors` to register). The configuration of a VM Manager (provider credentials, the
  platform URL its VMs use) lives in its `config_schema`, held by XTM Composer, never in the platform. The one
  gap (§4.4): a VM Manager also needs the platform to call *out* to it, which a collector does not do today.

## 5. Beyond: cloud VMs and AD labs

Once a VM-management collector can reach a cloud, the same design extends:

- **Cloud provider (Azure first)**: one resource group and VNet per lab, VMs from marketplace images, no public
  IP, deleted by deleting the resource group. State lives in cloud **tags** (`openaev-lab`, `openaev-tenant`,
  `openaev-expires-at`) so a periodic sweep enforces the TTL even after a crash. Marketplace images get a fresh
  machine-id / SMBIOS UUID (§3.4).
- **GOAD-Light from the Vulnerable Lab v3 golden snapshots** (rebuilding GOAD takes hours): its own
  non-peered VNet; domain machines cloned together and booted DCs-first; snapshots carry EDR identity (so the
  lab measures *execution, not detection*); leave out the Linux `dragonstone` (machine-id clash). Open: do the
  snapshots carry the OpenAEV agent, and can they leave the demo tenant?
- **Also**: a "Test in a lab" button (needs a `Lab` entity, §3.3 note); per-user/tenant quota and budget;
  macOS guests (Lima on Apple silicon, or EC2 Mac).

## 6. The end-to-end demo

The demo, step by step, and its setup are in [`demo/dry-run-demo.md`](./demo/dry-run-demo.md): Integrations →
VM marketplace → provision a WordPress target on Lima → atomic testing run on an existing VM and as a dry run.
Record a video of the full run on day 2 morning as a fallback; [`demo/lab.sh`](./demo/lab.sh) plays the same
loop through the API if the UI is not ready.

## 7. Delivery plan

The chunks, their status and the decisions are in
[`implementation-plan.md`](./implementation-plan.md). Development prerequisites (Lima, Rosetta, the `LAB`
flag, `openaev.agent-url`): "Disposable labs" in `docs/docs/development/environment-*.md`.

## 8. Out of all iterations

- **Detection results**: execution is measured; detection needs an EDR or SIEM in each lab, with its own
  identity (templates with an EDR installed at boot).
- **Billing** and customer-owned cloud accounts.
- **Clouds other than Azure** until the first one works.

## 9. What Airbus CyberRange suggests

Airbus CyberRange is a full cyber range: IT/OT topologies from a component library, isolated workspaces per
user, and "life generators" simulating user activity. Its public page mentions no API and no BAS/EDR
integration. Two ideas, for later:

- **Lab templates as a catalog** (its hub of ready-made VMs, topologies and scenarios): our marketplace
  templates (§4) could grow into shareable lab templates (OS, number of VMs, EDR, network).
- **CyberRange as one more provider**: if it exposes an API to start/stop an environment, a customer who owns
  one could run OpenAEV tests in it. Needs a partnership or their API documentation.

## 10. Open questions

**Iterations 1 & 3**

1. **Dry-run provisioning**: wire `LabRunJob` to provision the chosen marketplace target on a disposable VM
   (§4), so a dry run stands up a real target, not a blank VM.
2. **Multipass on Windows**: which address does a VM use to reach the backend, and is it stable across host
   reboots?
3. **Endpoints after destroy**: keep forever (results stay), archive, or delete after a retention period and
   lose the per-endpoint results?
4. **First VM creation reliability**: the first `limactl start` pays the image download and can exceed
   `CREATE_TIMEOUT` — pre-pull on startup, or a longer first-create timeout, instead of the warmup workaround.

**Iteration 2 (collectors)**

5. **First network-reachable provider**: Azure or an on-premise hypervisor (Proxmox, vSphere)? Which do
   customers ask for?
6. **Marketplace catalog shape**: structured template `{source, ref, path, readyCheck}` fed by a collector,
   replacing the hardcoded `LabTemplateCatalog`.
7. **Where the collectors live**: `OpenAEV-Platform/injectors` like the others, with catalog entries?

**Beyond**

8. **Platform reachability**: how cloud lab VMs reach an on-premise platform (private link, VPN, tunnel).
9. **Product**: in SaaS, who pays for the VMs — customer cloud account, or a Filigran service with a quota?
10. **GOAD snapshots**: do they carry the OpenAEV agent, and can they be copied out of the demo tenant?
11. **Scenario/simulation support**: the `Lab` entity and multi-inject binding of §3.3.
