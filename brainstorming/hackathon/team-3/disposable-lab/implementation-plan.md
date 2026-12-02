# Implementation plan: disposable lab

Inputs: [user stories (Notion)](https://app.notion.com/p/filigran/Product-Definition-a858fce17f2a83c0aded819b26891080),
[tech design](./tech-design.md), [demo script `lab.sh`](./demo/lab.sh).

**Iteration 1 goal**: the steps of `lab.sh`, in the Java code base, started from the launch dialog of user story 1.
Dev mode only: Lima, Linux VMs, the backend on the developer's machine.

Status: `DONE`, `IN REVIEW`, `IN PROGRESS`, `TODO`. Update this file as the chunks move.

- [Iteration 1](#the-three-run-modes): dev mode, the launch dialog, Lima.
- [Iteration 2](#iteration-2-xtm-composer-and-the-vm-catalog): the lab provider as an XTM Composer connector, and the VM catalog.

## The three run modes

The launch and relaunch dialog of user story 1 (mockup `atomic-launch.html`) offers three choices. The model
stores the one picked on the atomic testing it runs:

| Run mode | Dialog | Targets | VMs |
|---|---|---|---|
| `REAL_ASSETS` | Run on my real assets | The atomic testing's own targets | Today's behavior, unchanged |
| `LAB_VMS` | Run on lab VMs | Lab VMs picked in a table, filtered on the payload's platforms and architecture | Persistent, tagged `lab`: created once, never deleted by a run |
| `DISPOSABLE_VMS` | Run on disposable on-the-fly VMs | VMs created for this run | Created on the spot, deleted at the end, endpoints and traces kept (`lab.sh`) |

**Dry run means `DISPOSABLE_VMS`**, and only that mode. `LAB_VMS` is a lab run: like a dry run, it runs a copy
of the atomic testing, marked, whose results are never read as results on the real fleet (tech design §5.7),
but it is not called a dry run.

## From `lab.sh` to Java

| `lab.sh` step | In the backend | Chunk |
|---|---|---|
| `check`: tools, platform URL the VMs use | Startup check: the `LAB` feature flag and an `openaev.agent-url` that is not `localhost` | Chunk 2 |
| `create`: quota, N VMs in parallel, hostname `lab-<run>-<n>` | `LabProvider.create`, Lima implementation, quota on `openaev.lab.max-vms` | Chunk 2 |
| `install`: the platform's Linux installer, run as root | The installer the platform already generates (it uses `openaev.agent-url`), passed to `LabProvider.run` | Chunk 3 |
| `wait`: one endpoint with an active agent per VM, tag `lab` | Lab run job: polls the endpoints registered with the lab's hostnames | Chunk 3 |
| `group`: dynamic asset group on the hostname | **Dropped**: the run knows its endpoints, the copy targets them directly | — |
| `run`: copy the atomic testing, retarget, tag `dry-run`, launch | Copy as relaunch does, targets = lab endpoints, run mode stored on the copy, launch | Chunk 4, Chunk 5 |
| `results`: wait for the end, read the proof | The lab run job watches the copy's status until it ends | Chunk 4 |
| `destroy`: tag `lab-destroyed`, agents `INACTIVE`, delete VMs | Same, in one transaction, then `LabProvider.delete` | Chunk 4 |

## Chunks (iteration 1)

| # | Chunk | User story | Delivers | Depends on | Status |
|---|---|---|---|---|---|
| D1 | Tech design, iterations 1 to 3 | all | `tech-design.md` | — | DONE |
| D2 | Demo script `lab.sh` | US1 | The whole loop through today's API, verified on Lima (2 VMs, agents, dry-run copy, destroy) | — | DONE |
| **Chunk 0** | **Demo script of the dry-run feature** | US1, US2, US3 | [`demo/dry-run-demo.md`](./demo/dry-run-demo.md): the demo of the Java feature, step by step in the UI, and the shared contracts: it fixes the scope of the iteration | D2 | IN PROGRESS (kickoff questions open) |
| Chunk 1 | Model | US1, US2, US3 | `LabRun`: mode, status, VMs, lab endpoints, the copy it runs (tech design §5.2); migration; repository and its test (6 tests pass) | Chunk 0 | DONE (to commit) |
| **Chunk 1b** | **Feature flag `LAB`** | all | `PreviewFeature.LAB`, off by default: every chunk puts its code behind it | — | DONE (to commit) |
| Chunk 2 | Lab provider | US1 | `LabProvider` (create, run, delete, list), Lima implementation, configuration and startup check | Chunk 0 | TODO |
| Chunk 3 | Agent install and wait | US1 | Installer run in each VM; lab endpoints found, tagged `lab`, timeout | Chunk 2 (interface only) | TODO |
| Chunk 4 | Lab run job | US1, US3 | The state machine of a disposable run: quota, create, install, wait, launch the copy, watch it, destroy; orphan VMs deleted at startup | Chunk 1, Chunk 2, Chunk 3 | TODO |
| Chunk 5 | Launch API | US1 | Launch and relaunch take a run mode (and lab VMs for `LAB_VMS`); the list of lab VMs matching the payload; quota error | Chunk 1 | TODO |
| Chunk 6 | Launch dialog | US1, US3 | The three choices in Atomic testing (Launch now, Relaunch now) and Threat Arsenal (Run atomic test); lab VM table; quota message | Chunk 5 (API contract) | TODO |
| Chunk 7 | Lab and dry-run marks | US2 | `lab` chip on lab endpoints in Assets; dry-run mark on the copy (header, Atomic testings list) | Chunk 1 | TODO |
| Chunk 8 | End-to-end rehearsal | all | Chunk 0's demo played on the Java feature; `lab.sh` as fallback; video | Chunk 4, Chunk 6, Chunk 7 | TODO |

### Chunk 0: demo script of the dry-run feature (first)

Written before any code, with the PO: each step of the demo is a scope decision. Lives in `demo/` next to
`lab.sh`, as a README in the same format (talk track, what to show, expected result).

- The three run modes from the launch dialog: what the user picks, what they see while the lab comes up,
  where the results are, what stays after the run.
- One step per user story kept in iteration 1 (US1 launch, US2 marks, US3 quota), and the line where each
  stops.
- What is out (below), said out loud in the demo.
- The API contract Chunk 5 and Chunk 6 share (run mode values, launch body, lab VM list), and the `LabProvider`
  interface Chunk 2, Chunk 3 and Chunk 4 share: agreed here so the chunks start in parallel.
- Then: tech design §5 rewritten from the "Create lab" / "Destroy lab" injector to this launch entry point.

### Chunk 1: model

- Run mode enum (`REAL_ASSETS`, `LAB_VMS`, `DISPOSABLE_VMS`), stored on the lab run only (decision 6):
  nothing changes on `injects`, and an atomic testing that no lab run points at runs on its real assets.
- Lab run, tenant-scoped (`TenantBase`): status (`CREATING`, `INSTALLING`, `WAITING_AGENTS`, `RUNNING`,
  `DESTROYING`, `DONE`, `FAILED`), its VM names, its endpoints, the copy it runs, its error. US3 reads it to
  show what uses the quota. A `LAB_VMS` run is a lab run too (no create or destroy step): Chunk 5 reads the open
  ones to keep a lab VM to one run at a time.
- Migration through the `add-migration` skill.

### Chunk 1b: feature flag `LAB`

All the disposable lab code is behind one preview feature, off by default, the way `CATALOG` and `MARKING`
are. It is also the only switch: no separate `openaev.lab.enable`.

- `PreviewFeature.LAB` (`"LAB"`), switched on with `openaev.enabled-dev-features=LAB`
  (`application-dev.properties` for the demo). Front types regenerated (`yarn generate-types-from-api`).
- What each chunk puts behind it:

  | Chunk | While `LAB` is off |
  |---|---|
  | 1, model | Nothing to guard: the migration always runs, nothing reads `lab_runs` |
  | 2, 3, 4, provider and job | No startup check of the provider, the lab run job does nothing (`PreviewFeatureService.isFeatureEnabled`, never a Spring `@Conditional`) |
  | 5, API | New controllers (lab VMs of an atomic testing) carry `@RequirePreviewFeature(PreviewFeature.LAB)`: 404. Launch and relaunch keep their routes: a body with a lab run mode answers 404, no body works as today |
  | 6, 7, front | `isFeatureEnabled('LAB')`: today's launch dialog, no `lab` chip, no dry-run mark |
  | 9 to 16, iteration 2 | Assets > VMs, the catalog API, Install and Remove: same rules |

- Each chunk tests its off path: a lab run mode refused, the new routes answer 404.
- The GitHub issues carry the `feature-flag` label (the `split-tasks` skill asks for it).
- Removing the flag once the feature ships: delete the enum value and every check, in one PR.

### Chunk 2: lab provider

- `LabProvider`: `create(names)`, `run(name, script)` as root, `delete(name)`, `list(prefix)`.
- Lima implementation through the `limactl` command, VMs created in parallel, from the cloud image, never
  cloned (tech design §4.1).
- Switched on by the `LAB` feature flag (Chunk 1b), `openaev.lab.provider=lima`, `openaev.lab.max-vms=3`; refuses to start when `openaev.agent-url` is empty or `localhost` (found with `lab.sh`: the implant downloads from it).
- Unit tests on a fake process runner.

### Chunk 3: agent install and wait

- The platform's own Linux installer (`EndpointService.generateInstallCommand`), with the token of the
  tenant's **agent service account** (`AgentServiceAccountPrivilegeService.getTokenUserServiceAccountByTenant`,
  "Service integration"), piped to `LabProvider.run`. The install page already does this: it is the token
  every agent of the tenant uses, whoever launches the run (decision 4).
- Lab endpoints: the endpoints whose hostname is one of the run's VM names, with an active agent; tagged
  `lab`. A timeout fails the run.

### Chunk 4: lab run job

- A scheduled job, tenant-scoped like `AgentInactivityMonitorJob`, moves each lab run one step forward.
- Create: **one VM per platform of the payload** the provider supports (Linux in iteration 1), in the
  host's architecture (decision 5).
- Launch: the copy of the atomic testing, as relaunch builds it, targets the lab endpoints only, carries the
  run mode, and is launched.
- End: when the copy reaches a terminal status (or a timeout), destroy: tag `lab-destroyed`, agents
  `INACTIVE` (tech design §5.6), `LabProvider.delete`. Endpoints are never deleted.
- At startup: `LabProvider.list("lab-")` against the open lab runs, orphan VMs deleted.

### Chunk 5: launch API

- `POST /atomic-testings/{id}/launch` and `/relaunch`: optional body `{run_mode, lab_asset_ids}`. No body =
  `REAL_ASSETS`, today's behavior.
- `LAB_VMS`: the copy targets the picked endpoints; each must carry the `lab` tag and match the payload's
  platform, and **no other run in progress may use it**: a lab VM runs one test at a time (refused with the
  run that holds it).
- Relaunch in a lab mode behaves like relaunch today: the previous results are deleted (POC scope).
- `DISPOSABLE_VMS`: creates a lab run and returns at once; the copy shows "preparing the lab" until Chunk 4
  launches it.
- Lab VMs for a payload: endpoints tagged `lab`, filtered on its platforms and architecture, with the quota
  used and left.
- Quota full: an error listing the lab runs in progress (US3).
- No platform of the payload the provider can create (Windows, macOS in iteration 1): refused, with the
  platforms it supports.

### Chunk 6: launch dialog

- Atomic testing header (Launch now, Relaunch now) and Threat Arsenal (Run atomic test): one dialog, the
  three choices of the mockup, `REAL_ASSETS` selected by default.
- `LAB_VMS`: the table of lab VMs from Chunk 5. `DISPOSABLE_VMS`: the warning of the mockup, and the quota.
- English keys in `en.json`, other languages through the translation script.

### Chunk 7: lab and dry-run marks

- Assets > Endpoints: the `lab` tag as a chip (mockup `atomic-running.html`).
- Atomic testing header and list: the run mode of a dry run, visible at a glance.

## Parallel work (iteration 1)

- **Day one**: Chunk 1b first (a few lines, every chunk builds on it), Chunk 0 in the morning (PO with both devs, contracts agreed), then Chunk 1, Chunk 2 and Chunk 7 start together.
- **Dev A**: Chunk 2, then Chunk 3, then the provider side of Chunk 4.
- **Dev B**: Chunk 1, then Chunk 5, then the orchestration of Chunk 4.
- **Front (either dev, or the PO with Claude Code)**: Chunk 6 against the Chunk 5 contract from Chunk 0, then Chunk 7.
- **Last half-day**: Chunk 8. `lab.sh` stays the fallback if Chunk 4 is not ready.

## Out of iteration 1

- **US0, starter pack**: lab VMs created for each tenant and powered off between runs. In iteration 1,
  `LAB_VMS` uses endpoints already tagged `lab` (a `lab.sh create` + `install` makes them).
- **US4, lab findings apart**: findings are being refactored (#9679, #9680, label
  `refactoring-in-progress`): to agree with the owners of that refactor before any change.
- **US5, US6**: draft payloads on a lab, automatic safety assessment.
- **Number of VMs chosen by the user** for a dry run (decision 5).
- **US7, VM catalog**: iteration 2.
- **Other launch points**: scenarios, simulations, injects in a simulation, scheduling.
- **Windows hosts (Multipass), Windows and macOS guests, cloud VMs**: iterations 2 and 3.

## Decisions (iteration 1)

| # | Question | Decision (2026-12-01) |
|---|---|---|
| 1 | What is a dry run? | `DISPOSABLE_VMS` only. `LAB_VMS` is a lab run, marked but not called a dry run |
| 2 | Relaunch in a lab mode | Deletes the previous results, like relaunch today. POC scope: a later iteration keeps the real run's results |
| 3 | Two runs on the same lab VM at once | Not allowed: one run at a time per lab VM (Chunk 5) |
| 4 | Which token installs the agent in a lab VM | The tenant's OpenAEV agent service account, as the platform's installer already does; never the launching user's token (Chunk 3) |
| 5 | How many VMs a dry run creates | One per platform of the payload, by default. The user choosing it comes later |
| 6 | Where the run mode lives | On the lab run only: no column on `injects`, a large table; no lab run = real assets |
| 7 | Feature flag | Everything behind `LAB` (Chunk 1b), off by default |

## Iteration 2: XTM Composer and the VM catalog

Inputs: [tech design §6](./tech-design.md#6-design-iteration-2---xtm-composer-catalog), user story 7 (Notion),
VM catalog mockup [#10174](https://github.com/OpenAEV-Platform/openaev/pull/10174) (open, base
`hackathon-team3`).

**Goal**: two moves, on top of iteration 1.

- **The lab provider leaves the backend.** It becomes a connector in the integrations catalog, deployed by
  XTM Composer like the other injectors. The backend keeps the orchestration of iteration 1 (lab run job,
  launch API, dialog): only `LabProvider` changes hands.
- **Lab VMs come from a catalog.** Assets > VMs (#10174) lists VM templates; **Install** creates persistent
  lab VMs within the tenant's quota, which "Run on lab VMs" (`LAB_VMS`) then offers. In iteration 1 they were
  made by hand with `lab.sh`.

### What changes from iteration 1

| | Iteration 1 | Iteration 2 |
|---|---|---|
| `LabProvider` | Java, Lima through `limactl`, in the backend | A connector (Python, `pyoaev`), deployed by XTM Composer; the backend talks to it through a remote `LabProvider` |
| Provider configuration | `application.properties` | The connector's `config_schema` in the catalog: provider, credentials (secret), agent URL, maximum VMs |
| Lab VMs (`LAB_VMS`) | Endpoints tagged `lab`, made with `lab.sh` | Installed from Assets > VMs, tagged `lab` and with their template |
| Quotas | Running VMs: `openaev.lab.max-vms` | Two quotas: **installed** lab VMs per tenant (10 in #10174), **running** disposable VMs |
| VM catalog | — | Templates synced from a manifest, searched and filtered by the API instead of in the browser |
| Built-in Lima provider | The only one | Removed, or kept behind `openaev.lab.provider=lima` for development (decision 4) |

**The catch** (tech design §6.3): a container started by XTM Composer cannot drive Lima. In development the
connector runs on the developer's machine (`python -m disposable_lab`), next to Lima. Deployed, it needs a
provider it reaches over the network: Proxmox, vSphere or a cloud (iteration 3). Until one exists, iteration 2
works in development only.

### Chunks (iteration 2)

| # | Chunk | User story | Delivers | Depends on | Status |
|---|---|---|---|---|---|
| Chunk 9 | VM catalog UI | US7 | Assets > VMs: Active and Available tabs, facets, search, Install and Remove on a hard-coded list kept in the browser | — | DONE (#10174 merged; route and menu entry behind `LAB`, to commit) |
| Chunk 10 | Demo script of iteration 2 | US7, US1 | Like Chunk 0: the demo step by step, the contracts of chunks 11 to 15 | Chunk 9 | TODO |
| Chunk 11 | Lab provider contract | US1, US7 | How the backend calls the connector for `create`, `run`, `delete`, `list`, and how the connector answers; the catalog entry and its `config_schema` | Chunk 10 | TODO |
| Chunk 12 | Lab provider connector | US1, US7 | The Python connector in `OpenAEV-Platform/injectors`, Lima backend for development, image `openaev/injector-disposable-lab`, catalog entry | Chunk 11 | TODO |
| Chunk 13 | Remote `LabProvider` | US1, US7 | The backend side of Chunk 11: the lab run job of Chunk 4 works the same with the connector; the built-in provider per decision 4 | Chunk 11, iteration 1 | TODO |
| Chunk 14 | VM catalog API | US7 | Templates loaded from a manifest (as `catalog-integrators.json` is), search with facets, installed and available per tenant; the front of Chunk 9 reads it instead of its hard-coded list | Chunk 10 | TODO |
| Chunk 15 | Install and Remove | US7, US1 | Install: a lab run of a new kind that creates the template's VMs, installs the agent, provisions the template, tags `lab` and the template; quota of installed VMs. Remove: the destroy of Chunk 4. `LAB_VMS` lists them | Chunk 13, Chunk 14 | TODO |
| Chunk 16 | Template provisioning | US7 | One provisioning script per Linux template: Docker, then the Vulhub environment, Juice Shop, DVWA, WebGoat | Chunk 11 | TODO |
| Chunk 17 | End-to-end rehearsal | all | Chunk 10's demo, the connector run locally next to Lima | Chunk 12 to 16 | TODO |

#### Chunk 9: VM catalog UI (#10174)

Front only, today: hard-coded templates (`labVmCatalog.ts`), installed state in the browser's local storage,
quota of 10 lab VMs, the OpenAEV Vulnerable Lab v3 installed by default. Chunk 14 replaces the list, Chunk 15
the local storage.

#### Chunk 11: lab provider contract

The design question of the iteration, settled before Chunks 12 and 13 start (decision 1):

- **As an injector**: the connector declares contracts (`Create VMs`, `Run script`, `Delete VMs`, `List VMs`),
  the lab run job sends executions on the connector's queue and reads the callbacks. Reuses the injector
  channel as it is; the lab run job turns into a chain of internal executions.
- **As a new kind of connector**: the connector pulls its operations from a dedicated API, as XTM Composer
  pulls its instances. Cleaner model, more platform code.

#### Chunk 14: VM catalog API

- A template: name, category, author, description, platforms, VMs it needs, source and URL, CVEs, provisioning
  script (Chunk 16), whether the starter pack installs it.
- Loaded from a manifest shipped with the platform, synchronized like the integrations catalog. A collector
  that syncs the sources of user story 7 (Vulhub, GOAD, Metasploitable…) comes later.
- Licenses: VulnHub images are checked one by one before they enter the manifest.

#### Chunk 15: Install and Remove

- Install = a lab run without a copy to launch: create, install the agent, provision, tag `lab` and
  `lab-template:<id>`, keep the VMs. Remove = the destroy of Chunk 4: tag `lab-destroyed`, agents `INACTIVE`,
  delete the VMs.
- Install refused when the template's VMs do not fit the quota of installed VMs (as #10174 already shows).
- Templates the provider cannot run are shown but not installable: Windows templates (GOAD,
  Metasploitable 3, Vulnerable Lab v3) wait for iteration 3.

#### Chunk 16: template provisioning

Linux templates only, on the Ubuntu image of iteration 1: install Docker, then `docker compose up` of the
template (a Vulhub CVE environment, Juice Shop, DVWA, WebGoat). One script per template, run as root through
`LabProvider.run` after the agent.

### Parallel work (iteration 2)

- **First**: Chunk 10 with the PO, then Chunk 11 (the contract both sides build on).
- **Dev A**: Chunk 12, then Chunk 16 (connector side).
- **Dev B**: Chunk 13, then Chunk 15 (platform side).
- **Front**: Chunk 9 merged, then Chunk 14's front switch and the Install and Remove of Chunk 15.

### Out of iteration 2

- Windows templates and any provider a deployed connector can reach: iteration 3 (cloud, GOAD from the v3
  golden snapshots).
- The starter pack (US0), which installs the Vulnerable Lab v3: Windows, so iteration 3.
- A collector syncing the catalog sources; deals with hosted labs (Hack The Box, TryHackMe).

### Questions (iteration 2)

1. **Connector contract**: injector contracts and executions, or a new kind of connector (Chunk 11)?
2. **Two quotas**: installed lab VMs per tenant (10 in #10174) and running disposable VMs: both, each with
   its own message?
3. **Catalog source**: a manifest shipped with the platform first, a collector later?
4. **Built-in Lima provider**: removed (tech design §6.2), or kept for development so iteration 1 keeps
   working without the connector?
5. **Where the connector lives**: `OpenAEV-Platform/injectors`, with the other injectors?
