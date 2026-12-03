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

## 6. Design (iteration 2) - the VM page, Lab Collectors and VM Managers (XTM Composer catalog)

**Goal**: lab VMs become something a user browses and manages, not only something a dry run creates and
destroys. The user looks through a catalog of **images** of vulnerable machines, deploys one on the
**provider** of their choice, and finds it afterwards among their **active VMs**. The platform knows no single
provider and no single source of images: both come from collectors that an admin deploys from the catalog,
like any other integration.

> **Replaces the first draft of this section**: a "Disposable lab" injector, a container that XTM Composer
> runs and that `LabRunJob` calls. That design is dropped. A lab run (§5) still goes through `LabProvider`;
> what this section adds is **where the images come from** and **where the VMs live between runs**.

### 6.1 The big picture

```mermaid
flowchart LR
    subgraph SRC["Image sources"]
        S["Vulhub, GOAD, Ludus,<br/>Metasploitable, OWASP, VulnHub"]
    end
    subgraph COMP["XTM Composer: one container per collector"]
        LC["Lab Collectors<br/>one per source"]
        VMM["VM Managers<br/>one per provider"]
    end
    subgraph PLAT["Platform"]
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
| **Deployed** | From the connector catalog, run by XTM Composer, like every collector | Same; the Lima one runs next to the developer's machine (§6.5) |

### 6.2 The VM page: Assets > VMs

One page, two tabs, built on the marketplace components that Threat Arsenal and the scenario catalog already
use (hero, facet sidebar, cards grouped by category, list or grid view).

| | **Available** (`/admin/vms/available`) | **Active** (`/admin/vms`) |
|---|---|---|
| **Question** | What can I deploy? | What do I have, and where does it run? |
| **Content** | The images of the catalog, one card each | The VMs of the tenant, one card per deployment |
| **Fed by** | The Lab Collectors (§6.3) | An **Install** on a provider, through a VM Manager (§6.4) |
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
    RUN -. "target of a lab run" .-> LAUNCH["Launch dialog of an atomic testing<br/>Run on lab VMs, §5.3"]
```

The Active VMs **are** the lab endpoints of §5: endpoints tagged `lab`, with an active agent. This is what the
"Run on lab VMs" choice of the launch dialog lists, so a VM installed from the page can be targeted by an atomic
testing with no other step.

### 6.3 Available: images reported by Lab Collectors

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

### 6.4 Active: deploy an image on a provider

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
| `READY` | Installed | Deletes the VM; its endpoint stays, tagged `lab-destroyed`, its agents `INACTIVE` (§5.6) |
| `FAILED` | Failed, the error in a tooltip | Removes the card; the failed VM is already deleted |

**Providers**: the same image runs on any of them. The provider is a choice made at install time, and a provider
whose VM Manager is not deployed is not offered.

| Provider | VM Manager | VMs run on | Guest OS | Status |
|---|---|---|---|---|
| **Lima** | Lima VM Manager | The developer's machine | Linux (Ubuntu 24.04) | Built, in the backend (`LimaLabProvider`, §5.4) |
| **Filigran** | Filigran VM Manager | Infrastructure hosted by Filigran | Linux, Windows | Planned; the default provider of the page |
| **Azure** | Azure VM Manager | The customer's Azure subscription | Linux, Windows | Iteration 3 (§7.1) |
| **GCP** | GCP VM Manager | The customer's Google Cloud project | Linux, Windows | Iteration 3 |
| **AWS** | AWS VM Manager | The customer's AWS account | Linux, Windows | Iteration 3 |

**What every VM Manager does**: the operations of `LabProvider` (§5.4), now reached through a connector instead
of a Java class.

| Operation | Does | `LabProvider` |
|---|---|---|
| Availability | Says why it cannot create VMs (tool missing, system not supported), or that it can | `unavailableReason` |
| Platforms | The guest OS it can create | `platforms` |
| Create | VMs **from the cloud image, never cloned** (§4.1); the hostname is the VM name | `create` |
| Provision | Runs the image's recipe as root | `provision` |
| Install the agent | Runs the platform's installer, the only thing the platform runs itself in a VM | `installAgent` |
| Delete | Deletes the VM | `delete` |
| List | The VMs of a name prefix, to sweep the ones a crash left behind | `list` |

**The quota counts VMs, not cards**: an image of 5 VMs uses 5, whatever the provider, and the tenant's
installs and open lab runs share it (`openaev.lab.max-vms`).

### 6.5 Packaging: where each collector runs

Both families are `COLLECTOR` entries of the catalog (`catalog-integrators.json`), deployed from Integrations
and run by XTM Composer as containers, as §6.7 describes.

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

### 6.6 What is built, what is a mockup, what is left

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
| 6 | **A VM Manager a container can reach** (Azure first, §7.1): the page works outside dev mode | 4 |
| 7 | **Packaging**: collector entries in `catalog-integrators.json` with their `config_schema`, deployed by XTM Composer | 2, 6 |

### 6.7 How the catalog and XTM Composer work today

- **The catalog** is a manifest shipped with the platform
  (`openaev-api/src/main/resources/catalog/catalog-integrators.json`, 48 entries on 2026-12-01: 32 collectors,
  16 injectors), loaded at startup (`CatalogConnectorIngestionRunner`) or synchronized from an uploaded
  manifest (`CatalogSyncApi`). Each entry gives a container image, a version, a `config_schema` (JSON Schema of
  the configuration form) and `manager_supported`.
- **A connector instance** is one deployment of a catalog entry: its configuration values, encrypted when
  secret, and a requested status (started, stopped).
- **XTM Composer** is a separate Filigran service. It registers with the platform
  (`POST /api/xtm-composer/register`), reads the instances it manages
  (`GET /api/xtm-composer/{id}/connector-instances`: image, configuration, requested status), runs each one as
  a container, and reports its status and logs back.
- **A collector** is what the Lab Collectors and VM Managers are: it authenticates with its own token and talks
  to the platform's API, as the 32 existing ones do. The configuration of a VM Manager (provider credentials,
  the platform URL its VMs use) lives in its `config_schema`, held by XTM Composer, never in the platform.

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
