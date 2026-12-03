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
activity). See §8.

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

## 3. Design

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

### 3.3 VM management — from an in-process provider to an XTM-Composer-managed connector

Everything that touches a VM goes through one interface, **`LabProvider`**. Iteration 1 ships a single
in-process implementation, `LimaLabProvider` (behind `LAB`, dev only). Iteration 2 turns "where VMs run" into a
**VM-management connector family** deployed and run exactly like OpenAEV's existing collectors and injectors —
reusing the catalog, the connector-instance model and XTM Composer, not a new mechanism.

#### How the catalog and XTM Composer work today

- **Catalog manifest** `openaev-api/src/main/resources/catalog/catalog-integrators.json` — a list of
  `contracts`, each with `title`, `slug`, `container_image` (`openaev/collector-*`, `openaev/injector-*`),
  **`container_type`** (`ConnectorType`: `COLLECTOR`, `INJECTOR`, `EXECUTOR`, `SECRETS_PROVIDER`),
  `manager_supported`, and a **`config_schema`** (JSON Schema 2020-12 of the configuration form). It is
  ingested at startup by `CatalogConnectorIngestionRunner` → `CatalogConnectorIngestionService`, which turns
  each `config_schema` property into a `CatalogConnectorConfiguration` row (type, format, enum, required,
  `writeOnly`); it can also be re-synced through `CatalogSyncApi` (`POST …/sync`).
- **A deployed instance** is a `ConnectorInstancePersisted` (table `connector_instances`, `TenantBase`),
  `@ManyToOne CatalogConnector`, its configuration held as `ConnectorInstanceConfiguration` rows (key, a
  `jsonb` value, an `is_encrypted` flag) with a `requested`/`current` status
  (`REQUESTED_STATUS_TYPE{starting,stopping}` / `CURRENT_STATUS_TYPE{started,stopped}`).
- **Secrets**: a `config_schema` field of format `password` is encrypted on write. `XtmComposerEncryptionService`
  does hybrid RSA+AES-GCM against the composer's public key (setting `XTM_COMPOSER_PUBLIC_KEY`); **the platform
  never decrypts** — it hands the ciphertext to XTM Composer, which holds the private key.
- **XTM Composer** registers (`POST /api/xtm-composer/register`), **polls**
  `GET /api/xtm-composer/{id}/connector-instances` (each `XtmComposerInstanceOutput` = image + configuration,
  encrypted values included, + requested status), runs each as a container, and reports back (`PUT …/status`,
  `POST …/logs`, `PUT …/health-check`), across all tenants. The front gates the deploy buttons on
  `GET /api/xtm-composer/reachable` and renders the config form with `ConnectorInstanceForm.tsx`
  (react-hook-form + zod, built from the `CatalogConnectorConfiguration` rows; catalog browse under
  `integrations/catalog_connectors/`).

#### The mismatch to solve

Existing connectors move data in **one** of two ways: a **collector** polls a third-party source and **pushes**
into the platform over REST (`POST /api/collectors`, with `OPENAEV_TOKEN`, on its `COLLECTOR_PERIOD`); an
**injector** is **driven** by the platform through RabbitMQ. A VM-management provider is neither — the platform
(today `LabVmService` and `LabRunJob`) must call **out** to it and get a result back: `create` must complete,
`list` returns names, `installAgent`/`provision`/`delete` must report success. That **platform-initiated
request/response to a managed connector** is the one new primitive iteration 2 needs.

#### The design

```mermaid
classDiagram
    direction LR
    class LabProvider {
        <<interface>>
        +String name()
        +Optional~String~ unavailableReason()
        +Set~PLATFORM_TYPE~ platforms()
        +create(List~String~ names)
        +provision(name, script)
        +installAgent(name, installer)
        +delete(name)
        +List~String~ list(prefix)
    }
    class LimaLabProvider {
        <<@Component — BUILT, dev only>>
        -CommandRunner commandRunner
        -LimaScript limaScript
    }
    class ConnectorLabProvider {
        <<iteration 2 — not built>>
        resolves the ConnectorInstance for run.provider
    }
    class ConnectorInstancePersisted {
        <<connector_instances>>
        CatalogConnector catalogConnector
        requested / current status
    }
    class CatalogConnector {
        container_image
        container_type
        config_schema
    }
    class XtmComposerApi {
        poll · status · logs
    }
    LabProvider <|.. LimaLabProvider
    LabProvider <|.. ConnectorLabProvider
    ConnectorLabProvider --> ConnectorInstancePersisted : resolve + call
    ConnectorInstancePersisted --> CatalogConnector
    XtmComposerApi ..> ConnectorInstancePersisted : deploys & runs container
```

- Add a **VM-management `container_type`** (extend `ConnectorType`), with images `openaev/provider-lima`,
  `openaev/provider-azure`, … Its `config_schema` carries the provider credentials (`password` → encrypted),
  the platform URL the VMs use (today `openaev.agent-url`), the max VMs and the platforms it runs. Nothing new
  in the catalog / instance / Composer machinery — a provider is just another managed connector.
- A new `LabProvider` implementation, **`ConnectorLabProvider`**, resolves the started `ConnectorInstance`
  named by the run's `provider` and turns each `LabProvider` call into a request to it. `LabRun.provider` /
  `LabVmDetails.provider` already name the provider.
- **`LimaLabProvider` stays the in-process dev provider**: a container started by XTM Composer cannot drive
  Lima or Multipass (they create VMs on their own host — nested virtualization, host sockets). So a *deployed*
  instance must target a provider reachable over the network — a cloud, or an on-premise hypervisor REST API
  (Proxmox/vSphere). Dev stays in-process; deployment targets the network providers (so iteration 2 ships with
  the first such provider, §4).

| | Iteration 1 (built) | Iteration 2 |
|---|---|---|
| Provider | in-process `LimaLabProvider` bean | `ConnectorLabProvider` → a managed `ConnectorInstance` |
| Configuration | `application.properties` (`openaev.lab.*`, `openaev.agent-url`) | the catalog entry's `config_schema` (creds encrypted, VM-facing URL, max VMs) |
| Deploy / lifecycle | the backend process | XTM Composer runs the container, reports status / logs |
| Reaches a VM via | `limactl` on the host (`lima-vm.sh` / `.ps1`) | the provider's network API |

`LimaScript` runs `lima-vm.sh` / `lima-vm.ps1` (one `limactl` op per call); lab VMs forward **no** ports and,
on Apple silicon, start `--vm-type=vz --rosetta`. `unavailableReason()` runs `limactl --version` (cached) so
the launch and install refuse early on a host that cannot create VMs. VM names reach a root shell, so only
lowercase letters, digits and dashes are accepted.

> **Provider rule — never clone a lab VM** (§3.6): every provider must create each VM from the cloud image. A
> clone copies `/etc/machine-id`, and two Linux VMs with the same machine-id collapse to one endpoint.

### 3.4 VM marketplace — from a hardcoded catalog to a collector-fed template catalog

Once a VM exists, it is turned into a vulnerable target before the agent is installed. Today the recipe is
hardcoded; the target design makes the marketplace a **collector** — which is exactly what a collector is for:
pull definitions from an upstream source (Vulhub, GOAD, OWASP, VulnHub) and push them into the platform.

#### Today (built, hardcoded)

`LabVmService` provisions the target from `LabTemplateCatalog`, keyed by the entry id on
`LabVmDetails.template()`. **A client sends only the entry id, never a script** — the platform owns the recipe,
so a client can never ask a VM to run arbitrary commands.

```mermaid
classDiagram
    direction LR
    class LabVmService {
        <<@Service — BUILT>>
        +install(tenantId, LabVmDetails) LabVmInstall
        -create(tenantId, name, installer, templateId)
    }
    class LabTemplateCatalog {
        <<@Component — HARDCODED>>
        -Map VULHUB_TEMPLATES
        +provisioningScript(String templateId) Optional~String~
    }
    class VulhubTemplate {
        <<record>>
        String path
        int readyPort
    }
    class LabProvider {
        <<interface>>
        +provision(name, script)
    }
    LabVmService --> LabTemplateCatalog : provisioningScript(templateId)
    LabVmService --> LabProvider : provision(name, script)
    LabTemplateCatalog *-- VulhubTemplate
```

`VULHUB_TEMPLATES` is one hardcoded entry (`vulhub-wordpress-wp2shell` → `wordpress/CVE-2026-63030`, pinned
commit `9b90d42`, ready port 8080). `provisioningScript` builds a shell string (install Docker, shallow
`git fetch` the pinned commit, `docker compose up -d`, poll the ready port). Any unknown id stays a blank
Ubuntu. It is the **in-process stand-in** for the collector-fed catalog below — the same role the built-in
collectors in `io.openaev.collectors` play for the external, image-based ones.

#### The design — a VM-marketplace collector

A marketplace is a `COLLECTOR` catalog entry, deployed by XTM Composer like any collector (§3.3). It registers
(`POST /api/collectors`) and, on its `COLLECTOR_PERIOD`, **pushes template definitions** into the platform.

```mermaid
classDiagram
    direction LR
    class VulhubMarketplaceCollector {
        <<COLLECTOR container — not built>>
        openaev/collector-vulhub
    }
    class LabTemplateApi {
        <<not built>>
        +upsert(LabTemplate)
    }
    class LabTemplate {
        <<entity — not built>>
        String id, name
        String source, ref, path
        int readyPort
        PLATFORM_TYPE[] platforms
        String[] cves
    }
    class LabTemplateCatalog {
        +find(id) Optional~LabTemplate~
        +scriptFor(LabTemplate) String
    }
    class LabVmService
    class LabProvider {
        +provision(name, script)
    }
    VulhubMarketplaceCollector --> LabTemplateApi : POST templates (OPENAEV_TOKEN, period)
    LabTemplateApi --> LabTemplate : persist
    LabVmService --> LabTemplateCatalog : find + scriptFor
    LabTemplateCatalog --> LabTemplate : read
    LabVmService --> LabProvider : provision(name, script)
```

What changes:

- the marketplace is a **`COLLECTOR`** catalog entry (`openaev/collector-vulhub`, `openaev/collector-goad`…),
  deployed by XTM Composer like any collector; on its `COLLECTOR_PERIOD` it **pushes template definitions**
  through a new collector-facing `LabTemplateApi`;
- the hardcoded `Map` becomes a persisted **`LabTemplate`** catalog (entity + repository), each a *structured*
  template — `{source, ref, path, readyPort, platforms, cves}` — **not** a baked script, so GOAD/OWASP/VulnHub
  entries drop in with no new Java;
- the platform still **compiles the provisioning script itself** from the structured template
  (`LabTemplateCatalog.scriptFor`), so "the recipe is platform-owned, never client-supplied" still holds — now
  as "the collector supplies metadata, the platform builds the script";
- `LabProvider.provision(name, script)` is unchanged; `LabVmService` / `LabRunJob` resolve the template from the
  catalog instead of the hardcoded map.

#### Sequence — install and provision a target (built path, collector-ready)

```mermaid
sequenceDiagram
    actor User
    participant UI as VMs / Available
    participant API as LabVmInstallApi
    participant SVC as LabVmService
    participant CAT as LabTemplateCatalog
    participant PROV as LabProvider
    User->>UI: install "WordPress wp2shell…"
    UI->>API: POST lab-vm-installs { template id }
    API->>SVC: install(tenant, details)
    SVC-->>API: LabVmInstall(CREATING)
    Note over SVC: async, virtual thread
    SVC->>PROV: create([name])
    SVC->>CAT: script for template id
    alt template known
        CAT-->>SVC: script (docker compose up)
        Note over SVC: status PROVISIONING
        SVC->>PROV: provision(name, script)
    end
    Note over SVC: status INSTALLING
    SVC->>PROV: installAgent(name, installer)
    Note over SVC,PROV: agent registers → WAITING_AGENT → READY
```

Today `CAT` is the hardcoded `LabTemplateCatalog`; in the target design it reads the `LabTemplate` rows the
marketplace collector pushed. The call site and the `provision` contract do not change.

> **Dry-run gap**: provisioning is wired on this install path only. A `DISPOSABLE_VMS` run (§3.5) creates a
> blank VM — provisioning the chosen target on a *disposable* VM reuses this recipe but is not yet called from
> `LabRunJob`.

### 3.5 Running the test: `LabRunService` + `LabRunJob` (iteration 1)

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
| `DESTROYING` | tag `lab-destroyed`, agents `INACTIVE` (§3.7), `delete` the VMs | `DONE` / `FAILED` |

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
> likely home (§4; open questions, §9).

### 3.6 Agent identity: never clone a lab VM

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

### 3.7 Never delete the lab's endpoints

`injects_assets`, expectations, their traces and `agents` reference `assets` with `ON DELETE CASCADE`:
deleting the endpoints erases the test's results. The destroy step therefore **keeps** the endpoints, tags
them `lab-destroyed`, and sets their agents `INACTIVE` in the same transaction
(`AgentService.deactivateAgentsOfAssets`).

Why inactive: `agent_status` is stored, not computed; otherwise a destroyed lab shows active agents for up to
an hour and an inject that still targets them waits for an implant that never runs. An inactive agent is
skipped with a terminal `AGENT_INACTIVE` trace, so the test does not hang. If a VM comes back and re-registers,
its registration sets the agent `ACTIVE` again. Reusing `INACTIVE` avoids a new status (and its migration,
front, ES mapping and health counts).

### 3.8 Mark every lab run as a dry run

A lab run is a **rehearsal**: its results must never be read as real coverage.

| What | Mark | Set when |
|---|---|---|
| The copy that runs | title `[dry-run] …` (`[lab] …` on lab VMs); "Dry run" under its title with a spinner until it has executed; a `LabRun` points at it | the run is created |
| Each lab endpoint | tag `lab` (then `lab-destroyed`, §3.7) | its agent registers, before the copy is queued |

The original atomic testing is never run, so its results stay those of real assets. **Later (a first-class
flag)**: a dry-run flag set by the platform when the targets are lab endpoints, dry runs excluded by default
from dashboards / coverage / the MITRE matrix / findings, and a **guard** that refuses non-lab targets so an
untrusted payload tested "in the lab" can never reach a real machine.

**Naming** (implementation-plan decision 1): "dry run" = a run on disposable VMs; a run on lab VMs is a "lab
run". (The autonomous engine's plan mode also says "dry run" for a path designed *without* executing — a lab
dry run does execute, on disposable machines.)

## 4. Beyond: cloud VMs and AD labs

Once a VM-management collector can reach a cloud, the same design extends:

- **Cloud provider (Azure first)**: one resource group and VNet per lab, VMs from marketplace images, no public
  IP, deleted by deleting the resource group. State lives in cloud **tags** (`openaev-lab`, `openaev-tenant`,
  `openaev-expires-at`) so a periodic sweep enforces the TTL even after a crash. Marketplace images get a fresh
  machine-id / SMBIOS UUID (§3.6).
- **GOAD-Light from the Vulnerable Lab v3 golden snapshots** (rebuilding GOAD takes hours): its own
  non-peered VNet; domain machines cloned together and booted DCs-first; snapshots carry EDR identity (so the
  lab measures *execution, not detection*); leave out the Linux `dragonstone` (machine-id clash). Open: do the
  snapshots carry the OpenAEV agent, and can they leave the demo tenant?
- **Also**: a "Test in a lab" button (needs a `Lab` entity, §3.5 note); per-user/tenant quota and budget;
  macOS guests (Lima on Apple silicon, or EC2 Mac).

## 5. The end-to-end demo

The demo, step by step, and its setup are in [`demo/dry-run-demo.md`](./demo/dry-run-demo.md): Integrations →
VM marketplace → provision a WordPress target on Lima → atomic testing run on an existing VM and as a dry run.
Record a video of the full run on day 2 morning as a fallback; [`demo/lab.sh`](./demo/lab.sh) plays the same
loop through the API if the UI is not ready.

## 6. Delivery plan

The chunks, their status and the decisions are in
[`implementation-plan.md`](./implementation-plan.md). Development prerequisites (Lima, Rosetta, the `LAB`
flag, `openaev.agent-url`): "Disposable labs" in `docs/docs/development/environment-*.md`.

## 7. Out of all iterations

- **Detection results**: execution is measured; detection needs an EDR or SIEM in each lab, with its own
  identity (templates with an EDR installed at boot).
- **Billing** and customer-owned cloud accounts.
- **Clouds other than Azure** until the first one works.

## 8. What Airbus CyberRange suggests

Airbus CyberRange is a full cyber range: IT/OT topologies from a component library, isolated workspaces per
user, and "life generators" simulating user activity. Its public page mentions no API and no BAS/EDR
integration. Two ideas, for later:

- **Lab templates as a catalog** (its hub of ready-made VMs, topologies and scenarios): our marketplace
  templates (§3.4) could grow into shareable lab templates (OS, number of VMs, EDR, network).
- **CyberRange as one more provider**: if it exposes an API to start/stop an environment, a customer who owns
  one could run OpenAEV tests in it. Needs a partnership or their API documentation.

## 9. Open questions

**Iterations 1 & 3**

1. **Dry-run provisioning**: wire `LabRunJob` to provision the chosen marketplace target on a disposable VM
   (§3.4 gap), so a dry run stands up a real target, not a blank VM.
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
11. **Scenario/simulation support**: the `Lab` entity and multi-inject binding of §3.5.
