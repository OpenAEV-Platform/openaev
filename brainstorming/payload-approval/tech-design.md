# Payload Approval: Technical Design

**Status**: draft. §1 describes what is already on `main`; §2 onward is the approval design, **option A** of the
[draft spike](./draft-entity-spike.md) (a draft is a `payloads` row with a lifecycle status, no new entity),
worked out in full by Johanah Lekeu on branch `approval-path-same-table` — the design to review. Option E (a
separate mirror entity for drafts) was considered first and is kept, compacted, in §11, with the reasoning for
not choosing it; [options-comparison.md](./options-comparison.md) sums up both on functional, technical and cost
views.

**Builds on**: the Scenario Factory work (epic #5912, issue #8969): the platform side by Romuald Lemesle in
this repository, and the Python side (`scenarios` repository and its collector) by Laurent Giovannoni (§1.1).
The platform work started as one draft PR,
[#8731](https://github.com/OpenAEV-Platform/openaev/pull/8731) *immutable versions of payloads and
scenarios* (closed, not merged), and reached `main` as about fifteen smaller PRs (listed in §1.1).

**Decisions already taken**: [ADR-019](../../adr/ADR-019-catalogue-distribution-the-platform-verifies-the-collector-transports.md)
(catalogue distribution), [ADR-020](../../adr/ADR-020-immutable-payload-versions-under-a-shared-identity.md)
(immutable versions under a shared identity), [ADR-021](../../adr/ADR-021-payloads-recognised-by-a-hash-of-their-content.md)
(content hash). All three are still *Proposed*.

**Prototype**: an approval prototype exists on `feature/approval-prototype` (Soumaya Boussaha, POC
[#8366](https://github.com/OpenAEV-Platform/openaev/pull/8366), PRs #8417, #8888, #8906, #9470, #9761, #9821
and others). It is **not on `main`**: 37 commits ahead, and none of its code (approval status, `APPROVE`
capability, drafts) exists on `main`. §1 describes `main` only.

---

## 1. Prerequisite: payload versioning as implemented on `main`

### 1.1 Scenario Factory: two repositories, one pipeline

"Scenario Factory" has a **Python side**, built mainly by Laurent, and a **platform side** in this
repository, built mainly by Romuald. They meet at one contract, the **release** (a manifest plus files, each
listed with its SHA-256).

| Side | Repository | Main author | What it does |
|---|---|---|---|
| **Factory** (Python) | [`OpenAEV-Platform/scenarios`](https://github.com/OpenAEV-Platform/scenarios): `scenario-tools` CLI, `scenarios/`, `payloads/`, `policy/`, `schemas/` | Laurent Giovannoni | Turns platform exports into reviewed catalogue entries, freezes every payload version, and publishes signed-off releases on channels (`edge`, later `stable`) |
| **Transport** (Python) | [`OpenAEV-Platform/collectors`](https://github.com/OpenAEV-Platform/collectors/tree/main/scenarios), `scenarios/` collector | Laurent Giovannoni | Follows a channel, downloads the release, checks every file against the manifest, pushes it whole to the platform. Dry run by default (`SCENARIOS_DRY_RUN`) |
| **Platform** (Java / React) | `OpenAEV-Platform/openaev` (this repository) | Romuald Lemesle | Checks the release again (ADR-019), stores it per tenant, installs versions, runs them, revokes them (§1.2–§1.11) |

#### Flow 1: OpenAEV → factory (manual, reviewed)

```mermaid
flowchart LR
  subgraph A["Author's OpenAEV platform (Filigran or contributor)"]
    S[Scenario built and tested] -->|scenario export,<br/>UI or scenario-tools openaev export| E[export.zip]
  end
  subgraph F["scenarios repo (Python)"]
    E -->|scenario-tools intake<br/>+ request.yaml| PRQ[Pull request<br/>validate, policy POL-xxx,<br/>secret scan]
    PRQ -->|human review<br/>+ squash merge| M[(main:<br/>scenarios/, payloads/)]
    M -->|Release workflow, started by a maintainer<br/>approvals, 2 builds, verify, approve| REL[GitHub release<br/>manifest.json + archives<br/>+ payload version files]
    REL --> CH[channels branch<br/>edge.json pointer]
  end
```

The input is an ordinary **OpenAEV scenario export** (the `.zip` the platform's scenario export produces,
or its JSON), taken from the platform where the author built and tested the scenario, a Filigran one or a
contributor's. `scenario-tools openaev export` can also pull it through the API. `intake` strips what belongs
to that one platform (internal ids, dates, users, addresses) and turns each payload the scenario embeds into a
frozen version file under `payloads/`. So the loop is circular: a scenario leaves one OpenAEV platform as an
export, and comes back to every other platform as a catalogue release.

#### Flow 2: factory → OpenAEV (automated, the catalogue sync)

```mermaid
flowchart LR
  subgraph F["scenarios repo (Python)"]
    CH[channels branch<br/>edge.json pointer] --- REL[GitHub release<br/>manifest.json + files]
  end
  subgraph C["scenarios collector (Python)"]
    COL[Every PT1H: read pointer,<br/>download release,<br/>check sizes + SHA-256]
  end
  subgraph P["Each OpenAEV platform / tenant (Java)"]
    SYNC[Check files again,<br/>refuse an older release] --> CAT[catalog_releases<br/>+ catalog_items<br/>Available tab]
    CAT -->|install by a user<br/>or auto-install| V[payload versions<br/>+ scenarios]
    CAT -->|status REVOKED| RV[payload_revocations<br/>by catalogue]
  end
  CH --> COL
  REL --> COL
  COL -->|POST /api/catalog/sync<br/>multipart manifest + archives| SYNC
  SYNC -.->|answer: added / unchanged / refused<br/>a refusal also raises SYNC_BLOCKED| COL
```

**Not a two-way sync.** The loop is two separate one-way flows, and only the second is automated:

| Direction | How | Automated |
|---|---|---|
| Platform → factory (a scenario enters the catalogue) | Export by hand, `scenario-tools intake`, pull request, human review, merge, release workflow started by a maintainer | **No**: every step is manual and reviewed |
| Factory → platform (a release reaches a tenant) | Collector reads the channel every hour, downloads and checks the release, `POST /api/catalog/sync` | **Yes**, in this direction only |

What the platform calls "sync" (`/api/catalog/sync`, the `CATALOG_SYNC` right, the "Sync blocked" event) is
only the second flow:

- **One way**: the platform never sends anything back. Local payloads, customized copies and tenant
  revocations stay on that platform; an improvement reaches the factory only if someone exports it and opens a
  pull request on `scenarios`.
- **Per tenant**: each tenant keeps its own releases and refuses one older than the last it applied.
- **Idempotent**: sending the same release again changes nothing.
- **An offer, not an install**: a release fills the tenant's catalogue (`catalog_items`). Versions run only
  once installed, by a user or by auto-install (§1.6); Filigran's revocations are applied on the tenant (§1.8).

**Approval already exists, on the factory side.** A release is only built from reviewed pull requests:

- `scenario-tools approvals` names, per entry, who approved the pull request that last changed it (not a bot,
  not its author) and its **origin**: `filigran` (author is an organisation member) or `community` (with the
  `contributor`).
- Whoever starts the Release workflow is the **release approver** (`scenario-tools approve` writes
  `release_approver` in the manifest; the collector refuses a manifest without one).

What the platform keeps of this today: `origin` / `contributor` become the item's author ("Filigran" or the
contributor's name). `release_approver` is only echoed in the sync response; it is **not stored**. The
per-entry approvers are not read.

So the **payload approval this document designs is the tenant side**: a tenant deciding which versions may
run on *its* platform, whatever their origin: local payloads (never seen by the factory), customized copies,
collector payloads, and possibly catalogue versions despite their factory review (§9, question 1).

### 1.2 Data model

Legend: **🆕 New** = table added by the payload versioning / Scenario Factory work. **✏️ Changed** =
existing table that gained or lost columns. Unmarked = existing table, unchanged.

```mermaid
flowchart LR
  PI["🆕 payload_identities"]
  P["✏️ payloads<br/>(one row per version)"]
  PR["🆕 payload_revocations"]
  IC["injectors_contracts"]
  I["injects / steps"]
  G["✏️ grants<br/>(THREAT_ARSENAL)"]
  CR["🆕 catalog_releases"]
  CI["🆕 catalog_items"]
  CC["🆕 content_changes"]

  PI -- "1..n versions" --> P
  PI -. "latest_version" .-> P
  PI -. "older_versions_kept_for" .-> P
  P -. "base (customized copy)" .-> P
  PR -- "0..1 per version" --> P
  IC -- "one action per version" --> P
  I -- "runs" --> IC
  G -- "resource = identity" --> PI
  CR -- "brings" --> CI
  CI -. "same repository + external_id + version" .-> PI
  CC -. "history of" .-> P

  classDef new fill:#d9f7e8,stroke:#1a7f4b,stroke-width:2px,color:#0b3d24
  classDef changed fill:#fff4d6,stroke:#b07a00,stroke-width:2px,color:#4a3300
  class PI,PR,CR,CI,CC new
  class P,G changed
```

#### `payload_identities`: what every version of a payload shares

**Before the Scenario Factory**, a payload was one `payloads` row: its origin (`payload_external_id`,
`payload_source`, `payload_collector_type`) sat on that row, unique per tenant, and an edit changed it in
place. **Now** a payload is one `payload_identities` row (`PayloadIdentity`) and one `payloads` row per
version, linked by `payloads.payload_identity`, numbered by `payloads.payload_version`, unique on
`(payload_identity, payload_version)`. An inject still runs one version row, through that version's contract
(§1.5): the identity is what tells that two contracts are the same payload.

| Column (`PayloadIdentity`) | Holds | Before |
|---|---|---|
| `payload_external_id`, `payload_source`, `payload_collector_type` | Origin, shared by every version | On `payloads`, dropped from it |
| `payload_identity_repository` | The catalogue repository that releases the versions; `null` for a local payload. Not null = **managed** (`isManaged()`): versions read-only, never deleted (§1.3) | — |
| `payload_identity_latest_version` | The version shown in the Threat Arsenal: the installed catalogue one, or the newest local one. `null` on a managed identity = **uninstalled** (`isUninstalled()`), rows kept | — |
| `payload_identity_older_versions_kept_for` | The latest version when the user chose *"Keep them on v1.0.0"*; a newer one shows the banner again (§1.6) | — |

What reads the identity:

| Concern | Rule |
|---|---|
| Numbering | The next number comes from the identity's newest version, under a lock on the identity (§1.4) |
| Catalogue | A catalogue item is the same payload as an identity with the same `repository` + `external_id`. Uniqueness is `(tenant_id, external_id)` for a local identity, `(tenant_id, repository, external_id)` for a catalogue one |
| Customize | A customized copy is a **new identity** (`MANUAL`, no repository); each of its versions points to its Filigran version row through `payload_base` (§1.7) |
| Rights | `THREAT_ARSENAL` grants target the identity, no longer the contract: one grant covers every version (§1.9) |
| Delete | Deleting the last version deletes the identity and its grants (DB triggers, §1.3) |
| Not on the identity | Revocation, the content hash, usages: all per version row |

**Migration** (`V6_20261110090000000__Payload_identities`): every existing payload became its own identity,
with the identity id equal to its `payload_id`, at version `1.0.0`. The grants followed in `…090100000`,
the catalogue columns in `…110000000`.

**For approval**: the identity groups versions for numbering, display and rights, but it does not say which
content was approved, so an approval belongs on the version row, as a revocation does (§1.12).

### 1.3 Rules on a version

Enforced by JPA listeners on `Payload` and DB triggers, so they hold whatever code path writes or deletes.

**Can a version be deleted?** Only a **local, unused** one:

| Kind of version | Delete | Why / how |
|---|---|---|
| Catalogue version (`identity.repository != null`, "managed") | **Never** | `PayloadDeleteGuard` refuses. *Uninstall* (`DELETE …/catalog/installed-payloads/{payloadId}`) is **not** a delete: it sets `latest_version = null` and keeps every row, so the catalogue offers it again |
| Any version an inject or step runs | **Never** | `PayloadDeleteGuard` refuses with `PayloadInUseException`, listing the usages |
| Local version, not used | Yes, through the **legacy** `DELETE /api/tenants/{t}/payloads/{payloadId}` (`rest/payload/PayloadApi`, `@Deprecated`, kept for client-python) | The UI offers **no** "delete this version" action: the Versions tab only shows, moves and revokes |

So the two "after delete" rules below are **safety nets** for that legacy route (and for any future one), not
a user-facing feature. Example: a local payload saved as 1.0.0 → 1.1.0 → 2.0.0, nothing runs 2.0.0, a
client-python script deletes 2.0.0: the Threat Arsenal must then show 1.1.0 rather than nothing.

| Rule | Applies to | Where |
|---|---|---|
| A catalogue version is never changed | Catalogue versions | `PayloadChangeGuard` (`@PreUpdate`) throws `CatalogPayloadReadOnlyException` |
| A catalogue version, or any version in use, is never deleted | All versions | `PayloadDeleteGuard` (`@PreRemove`) |
| Deleting the version shown makes the highest remaining one the shown one | Local payloads with several versions (legacy delete route) | `PayloadLatestVersionListener` (`@PreRemove`) |
| Deleting the last version deletes the identity and its `THREAT_ARSENAL` grants | Local payloads (legacy delete route; a tenant deletion in SQL) | DB triggers `trg_delete_payload_identity_without_version`, `trg_delete_payload_identity_grants` |
| A revocation or a lift is always announced | All versions | `PayloadRevocationListener` publishes `PayloadRevocationChanged` |

A **local** version is *not* immutable: an edit that changes no hashed field (or with `CATALOG` off, or
on a payload sent by a collector) still updates the row in place.

### 1.4 How a version is numbered: the content hash

`Payload` fields carry `@Hashed` or `@NotHashed` (a test fails on a field with neither). The canonical form is
RFC 8785 JSON of the hashed fields, plus the attack patterns of the contract; files enter by the SHA-256 of
their bytes (`PayloadContentHashService`).

**The annotation says which semver number a change of the field bumps.** Each field of `Payload` (and of its
subclasses `Command`, `Executable`, `FileDrop`, `DnsResolution`, `NetworkTraffic`, `AiAttack`) carries one of:

| Annotation | Meaning | Example on `1.2.3` |
|---|---|---|
| `@NotHashed` | Not content: a change never makes a version (id, status, tenant, identity, version, base, author, grants, dates) | stays `1.2.3` |
| `@Hashed(change = Hashed.Change.PATCH)` | Text, descriptive metadata | `1.2.4` |
| `@Hashed(change = Hashed.Change.MINOR)` | What it runs or checks | `1.3.0` |
| `@Hashed` **(no `change`: the default is `MAJOR`)** | What it needs or offers to run: injects using it may have to adapt | `2.0.0` |


The fields, as annotated today:

| Bump | Fields |
|---|---|
| `PATCH` | `payload_name`, `payload_description`, the attack patterns of the contract (`payload_attack_patterns`, set in `PayloadContentHashService`) |
| `MINOR` | `payload_cleanup_command`, `payload_expectations`, `payload_expected_security_platforms`, `payload_detection_remediations`, `payload_output_parsers`; `Command.content`; `Executable.executableFile`; `FileDrop.fileDropFile`; `DnsResolution.hostname`; `NetworkTraffic` ip / port src and dst, protocol |
| `MAJOR` (default) | `payload_platforms`, `payload_cleanup_executor`, `payload_elevation_required`, `payload_arguments`, `payload_prerequisites`, `payload_execution_arch`, the payload type; `Command.executor`; every hashed field of `AiAttack` |

Two more rules in `PayloadChangeKind`:

- **Removing an item is always `MAJOR`**, whatever the field says: an expectation, an output parser or a
  platform dropped from a list bumps the major version (editing an item in place keeps the field's own kind).
- **The highest bump wins**: a save that changes the description (`PATCH`) and the command (`MINOR`) gives
  `1.3.0`. A save that changes only `@NotHashed` fields gives no version at all, and the row is updated in
  place (§1.3).

The number is computed from the **newest** version of the identity, not from the one edited: saving a change
on `1.0.0` while `1.1.0` exists gives `1.2.0` (`PayloadLocalVersioning.addVersion`, under a lock on the
identity so two saves at once do not take the same number).

### 1.5 An inject runs one version, through its contract

**The objects, before versioning.**

| Object | Table | What it is |
|---|---|---|
| **Injector** | `injectors` | The component that executes: an injector process or the OpenAEV implant. Those that run payloads have `injector_payloads = true` |
| **Injector contract** | `injectors_contracts` | One thing an injector can do, with the form an inject fills (`injector_contract_content`, JSON), its attack patterns, domains, tags. Linked to its injector(s) through `injectors_injector_contracts`. A contract **built from a payload** has `injector_contract_payload` set (one contract per payload, `OneToOne`). The Threat Arsenal calls a contract an **action** |
| **Payload** | `payloads` | The content a payload-capable injector runs: command, executor, arguments, cleanup, expectations… |
| **Inject** | `injects` | A step of a scenario / simulation / atomic testing. Points to **a contract** (`inject_injector_contract`), never to a payload, and stores the values the user typed (`inject_content`) |

```mermaid
flowchart LR
  I[inject<br/>inject_content = argument values] -->|inject_injector_contract| C[injector contract = action<br/>form, attack patterns, domains]
  C -->|injector_contract_payload, 1-1| P[payload<br/>command, arguments, cleanup]
  C -->|injectors_injector_contracts| J[injector / implant<br/>injector_payloads = true]
```

So the inject reaches the payload **through its contract**: `inject → contract → payload`. Saving a payload
calls `PayloadService.synchroniseInjectorContractBasedOnPayload`, which rebuilds the contract's form from the
payload's arguments and links it to the tenant's payload injectors. Before versioning, editing a payload
changed it in place, so **every inject using it, running simulations included, ran the new content at once**.

**Why versioning.** Filigran now publishes payloads as releases (1.0.0, then 1.1.0), and a simulation built
on 1.0.0 must keep running exactly that content when 1.1.0 arrives (ADR-020). With one row changed in place, a
catalogue update or a local edit rewrote the content under running simulations and scheduled scenarios, and
there was no way to revoke one content while keeping another, to customize a Filigran payload and still take
its updates, or to roll a scenario back to the payloads it ran.

**What versioning changes.** A version is a new `payloads` row, and the contract stays one-to-one with a
payload row, so **each version gets its own contract**.

### 1.6 Upgrading an inject to a newer version

Nothing upgrades an inject on its own: a new version leaves every inject where it is, and a user moves them.

**What can be upgraded.** Scenario injects, atomic testings and chained-scenario steps. **Simulation injects
never move**: a simulation keeps the versions it was created with (`PayloadVersionService.injectsOn` /
`stepsOn` leave them out).

**Two ways to upgrade:**

| Way | Where | What happens |
|---|---|---|
| **One inject** | Inject form (create or edit), *version* select (#9499). Shown only when the payload has several installed versions | The latest version is preselected for a new inject. Revoked versions are hidden, except the one the inject already runs. Switching keeps the argument values both versions share, gives new arguments their default, drops removed ones, and warns about required arguments left empty |
| **Many injects at once** | Threat Arsenal → action drawer → **Versions** tab: each version lists the injects and steps on it; select them, pick the target version, **Move** (`POST …/threat-arsenal/{actionId}/usages/move`) | Each inject is checked alone; the others still move. It stays put when it is no longer on that version (`NOT_ON_THIS_VERSION`), the user cannot edit its scenario (`MISSING_RIGHT`), or the target version adds an error the inject did not have, e.g. a new required argument with no value (`NOT_COMPATIBLE`) |

**How the user is prompted** (all with the `CATALOG` preview on):

```mermaid
flowchart TD
  N1[User saves a local payload<br/>with a content change] --> S[New version created]
  N2[User installs a newer<br/>catalogue version] --> S
  N3[Auto-install after a release] --> S
  S --> Q{Injects still on<br/>an older version?}
  Q -->|no| Done[Nothing to do]
  Q -->|yes, after a save| T[Versions tab opens at once<br/>'Saved as v1.1.0. 3 injects still use v1.0.0.<br/>Move them below, or keep them where they are.']
  Q -->|yes| B[Threat Arsenal card banner<br/>'3 injects use an older version' + Move]
  N2 -.-> NT[Notification NEW_PAYLOAD_VERSION<br/>to subscribers of each scenario still on the older version]
  B --> T2[Versions tab, older version expanded]
  T --> M{User choice}
  T2 --> M
  M -->|Move| MV[Injects move to the chosen version]
  M -->|Keep them on v1.0.0| K[Banner hidden until<br/>a newer version arrives]
```

1. **Right after a save** that made a new version (`useAfterNewVersion`): the card is replaced by the new
   version's, and if injects are left on older versions, the **Versions** tab opens straight away with the
   note *"Saved as v1.1.0. 3 injects still use v1.0.0. Move them below, or keep them where they are."*
2. **On the Threat Arsenal card** (`useThreatArsenalCardBanner`): a warning banner *"3 injects use an older
   version"* with a **Move** button, which opens the Versions tab on the older version. A revoked version's
   banner takes priority.
3. **By notification**: installing a newer catalogue version by hand sends `NEW_PAYLOAD_VERSION` to the
   subscribers of each scenario still running an older one (`PayloadInstallNotificationListener`). An
   auto-installed version is reported with its release (`INSTALLED_AUTOMATICALLY`). A local save sends none.
4. **When the old version is revoked**, the prompt becomes a blocker: the Versions tab says *"These injects
   will fail. Move them to another version."*, and the scenario launch check (`ScenarioLaunchCheckDrawer` →
   `RevokedInjectsFix`) offers **Move to this version** before the launch is allowed.

**Declining**: *"Keep them on v1.0.0"* (`PUT …/older-versions-kept`) hides the card banner and records the
choice on the identity (`payload_identity_older_versions_kept_for` = the latest version). The banner comes back
when a newer version arrives, or with *"Show the banner again"*.

### 1.7 How versions are created: customize version vs catalog version

Not versioned: a payload sent by a **collector** (`isFromCollector`) stays one version, because the collector
finds it by external ID (legacy `openaev` collector upsert, kept per ADR-019).

#### Who can create a version of a catalogue payload

**Only Filigran.** A user cannot save a new version of a payload installed from the catalogue:

| Source of a new version | Local payload | Catalogue payload (`identity.isManaged()`) |
|---|---|---|
| User save | Yes, `PayloadLocalVersioning` (§1.4) | **No**: `newVersion` returns no version for a managed payload, so the save falls back to an in-place update, which `PayloadChangeGuard` (`@PreUpdate`) refuses with `CatalogPayloadReadOnlyException` |
| Catalogue release | — | Yes: installed by a user or by auto-install, as a new row of the Filigran identity that becomes `latest_version` |

To change a catalogue payload, the user **customizes** it: the change becomes a local payload with its own
identity and version line, based on the Filigran version (below). So every version a user makes is a local
version, and the approval rules for local versions cover it. Catalogue versions reach a tenant only through
a release, which leaves the question of §1.12: does the tenant still approve them, or trust the release?

#### Customized copy vs catalogue version

A customized copy is a **separate local payload**, with its **own identity and its own version line**, that
points to the **exact Filigran version row** it was copied from (`payloads.payload_base`).

```mermaid
flowchart LR
  subgraph FIL["Filigran identity (catalogue, read-only)"]
    F1["v1.0.0"] --> F2["v1.1.0"] --> F3["v2.0.0"]
  end
  subgraph COPY["Copy identity (local, MANUAL)"]
    C1["v1.0.0<br/>base = Filigran v1.0.0"] -->|local save| C2["v1.1.0<br/>base = Filigran v1.0.0"]
    C2 -->|take update to v2.0.0<br/>3-way merge| C3["v2.0.0<br/>base = Filigran v2.0.0"]
  end
  F1 -. Customize .-> C1
  C1 -. base .-> F1
  C2 -. base .-> F1
  C3 -. base .-> F3
```

**Customize** (`PayloadCustomizationService.customize`, only on a Filigran version that is not revoked):

- duplicates the Filigran version into a **new identity**: source `MANUAL`, no repository, no external id,
  status `UNVERIFIED`, version `1.0.0`, name `"<name> (customized)"`, and its own action (contract) with the
  Filigran action's attack patterns, domains and tags;
- sets `payload_base` = the Filigran version row it was copied from.

**Evolving the copy on its own**: saving the copy is a normal local save (`PayloadLocalVersioning`), with two
differences:

- only the `CustomizableField`s may change: command executor and content, cleanup executor and command,
  arguments, prerequisites (block `EXECUTION`) and platforms (block `PLATFORMS`). Any other change (name,
  description, expectations, output parsers, …) is refused: *"A customized copy only changes its commands,
  arguments, prerequisites and platforms"*;
- each new version of the copy **keeps the same base** (`candidate.setBase(current.getBase())`).

So yes: Filigran can move to v1.1.0, then v2.0.0, while the copy goes 1.0.0 → 1.1.0 → 1.2.0, all still based on
Filigran v1.0.0. Nothing forces the copy to follow.

**Upgrading the copy's base to a newer Filigran version** (`PayloadCustomizationService.update`): yes, possible,
by hand:

1. **Prompt**: when a newer Filigran version is installed by hand, the copies built on an older one get a
   `BASE_UPDATE_AVAILABLE` notification ("Filigran v2.0.0 is available"); the copy's drawer shows the update,
   with the release notes of the Filigran versions in between.
2. **Target**: always the Filigran identity's **latest** installed version, if it is newer than the base and
   not revoked (`PayloadCustomizationMerge.newerVersion`). The user cannot pick an intermediate version.
3. **Only the copy's latest version** takes an update (`NOT_LATEST` otherwise).
4. **Three-way merge** per customizable field, comparing *base* (old Filigran), *applied* (new Filigran),
   *local* (the copy):

   | Changed by | Result (`MergeStatus`) |
   |---|---|
   | Filigran only | `TAKE_APPLIED`: the new Filigran value |
   | The copy only | `KEEP_MINE`: the copy's value |
   | Both, to different values | `CONFLICT` on the whole **block** (`EXECUTION` or `PLATFORMS`): the user picks one side per block (`MergeChoice`); the update is refused until every conflict is settled |

   Every non-customizable field (name, description, expectations, parsers, remediations…) simply follows the
   new Filigran version. Attack patterns and domains come from the new Filigran action; the copy keeps its tags.
5. **Result**: a **new version of the copy** (numbered by the change kind, `PATCH` when nothing hashed
   changed) whose `payload_base` is the new Filigran version. Injects stay on the older copy version until
   moved (§1.6, *Upgrading an inject*).

What is **not** possible today:

- moving a copy's base **backwards**, or to a Filigran version other than the latest;
- rebasing an **older** version of the copy;
- turning a copy back into the Filigran payload: to drop the customization, the user moves the injects to a
  Filigran version and stops using the copy.

When the base is **revoked** (by Filigran or the tenant), the copy is **not** revoked with it: revocation is
checked on the version an inject runs (`PayloadRevocationService.refusal` reads `inject → payload` only), so
the copy keeps running. On `main` nothing warns about it either: the "Its Filigran base vX is revoked" banner
was in the draft PR #8731 and did not land. A revoked base only means that a copy cannot be *created* from it
(`REVOKED`) and that it is never offered as an update target. In the UI, the copy's trust line shows a
*"New base v2.0.0"* chip when an update is available.

### 1.8 Revocation: the only "stop" that exists today

A revocation is per tenant and per version.

| | By a tenant admin | By the catalogue |
|---|---|---|
| Made by | `POST /api/tenants/{t}/payloads/{payloadId}/revocation` with a reason | `catalog_item_status = REVOKED` in a release, applied by `applyCatalogueRevocations` |
| Lifted by | `DELETE` same route | the catalogue clearing it; a user lift is refused ("Revoked by Filigran: cannot be lifted") |
| Right | `REVOKE_THREAT_ARSENALS` (child of `MANAGE_THREAT_ARSENALS`; roles with `DELETE_THREAT_ARSENALS` got it in the migration) | — |

**Enforcement points**, all reading `PayloadRevocationService`:

1. **Launch**: `HealthCheckUtils.runRevocationChecks` / `runSimulationRevocationChecks` add a
   `PAYLOAD / REVOKED` error check when an enabled inject runs a revoked version (called from `InjectService`
   and `ExerciseService`), so the launch is refused.
2. **Execution**: `Executor.executePhase1` throws `UnexecutableInjectException` before any work.
3. **Implant fetch**: `ExecutableInjectService.getExecutablePayloadInject` refuses an agent that fetches the
   payload after the revocation.
4. **Versions**: a revoked version cannot be chosen, moved to, or customized.

### 1.9 Rights

- `THREAT_ARSENAL` grants now target the **identity**, not the contract: one grant covers every version
  (migration `…090100000`). A new version duplicated by `PayloadLocalVersioning` carries the grants of the
  version it comes from.
- Capabilities used: `ACCESS_THREAT_ARSENALS` (read, search, versions, usages, catalogue browse),
  `MANAGE_THREAT_ARSENALS` (write, create, install, move), `DELETE_THREAT_ARSENALS` (uninstall),
  `REVOKE_THREAT_ARSENALS`, and `CATALOG_SYNC` / `CREATE` for the collector.

### 1.10 History and notifications

- Every install, uninstall, revoke, lift, update, rollback and **version-creating** save writes a
  `content_changes` row (`ContentChangePublisher` → `ContentChangeListener`), shown in the History tab with the
  diff of the version (`ContentHistoryService`, `POST …/threat-arsenal/{actionId}/history/search`). A save that
  updates a version in place (`PayloadUpdateService.updateInPlace`) writes none: only
  `PayloadLocalVersioning.addVersion` publishes `SAVE`. A row names its version by `(contentId, version)`, and
  the diff reads versions by that string.
- Notification events (`NotificationTriggerEventType`): `PAYLOAD_REVOKED` and `NEW_PAYLOAD_VERSION` (on
  scenarios), `REVOKED`, `REVOCATION_LIFTED`, `BASE_UPDATE_AVAILABLE` (on payloads), `INSTALLED_AUTOMATICALLY`,
  `RELEASE_RECEIVED`, `SYNC_BLOCKED` (on catalogue sync). Published in the transaction, sent after commit
  (`CatalogEvents`).

### 1.11 API surface (tenant routes only)

| Route | Purpose |
|---|---|
| `GET …/threat-arsenal/{actionId}/versions` | Versions of the action's payload, newest first |
| `GET …/threat-arsenal/{actionId}/changes` | What this version changed since the previous one |
| `GET …/threat-arsenal/{actionId}/usages`, `/usages-count` | Injects and steps on each version |
| `POST …/threat-arsenal/{actionId}/usages/move` | Move usages to another version |
| `PUT` / `DELETE …/threat-arsenal/{actionId}/older-versions-kept` | Dismiss / restore the older-version banner |
| `POST` / `DELETE …/payloads/{payloadId}/revocation` | Revoke / lift |
| `GET …/catalog/payloads/{externalId}/versions[/{version}/content]` | Browse the catalogue |
| `POST …/catalog/payloads/{externalId}/versions/{version}/install`, `/install-all` | Install |
| `DELETE …/catalog/installed-payloads/{payloadId}` | Uninstall |
| `POST /api/catalog/sync` | Collector pushes a release |

### 1.12 What this means for approval

Points the approval design has to take into account, to be discussed in §2 onward:

- **The unit to approve is the version row** (`payloads.payload_id`): it is what an inject runs, it has its
  own action, and a catalogue version never changes. An approval on the identity would not say which content
  was approved.
- **A local version is not immutable**: a save with no hashed change updates it in place. An approval must
  either be dropped on such a save or the save must always create a version once the version is approved.
- **The content hash already exists**: `payload_content_hash` can record *what* was approved and detect that
  the content changed after it.
- **Revocation is the existing model to copy**: a per-tenant, per-version row (`payload_revocations`), a
  dedicated capability, and the same three enforcement points (launch check, executor, implant fetch).
  "Not approved" could be one more refusal reason in `PayloadRevocationService.refusal`, or its own service
  read at the same places.
- **Simulations keep their version**: approving or rejecting a newer version never touches a running
  simulation; only scenario injects, atomic testings and steps can move.
- **Catalogue versions** come from Filigran with a `release_approver` in the manifest. Whether a tenant still
  approves them, or trusts the release, is a decision to take.
- **Collector payloads** are not versioned (one row, updated in place): approval needs a rule for them.
- **`payload_status`** (`UNVERIFIED` / `VERIFIED` / `DEPRECATED`) is unrelated to approval today; reuse it or
  not is a decision to take.
- The prototype on `feature/approval-prototype` was built on top of an earlier state of this model; its
  approval columns, capability and drafts must be re-checked against §1.2–§1.8 before reuse.

---

## 2. Goal and principles

**Need**: maker-checker on Threat Arsenal content. An **author** (user A) creates payloads and drafts new versions
but cannot make anything runnable. An **approver** (user B, *Approve content* right) publishes: A's drafts after
review, their own drafts, or a version saved directly with no draft at all.

**Chosen design**: option A of the [draft spike](./draft-entity-spike.md) (§3 there compares it with option E). A
draft is an ordinary `payloads` row carrying a lifecycle status; **publish** numbers it under the identity's
existing lock and gives it its injector contract, reusing `main`'s own save path. No second table, no mirrored
model, no sync test to keep two schemas in step.

| Principle | Consequence |
|---|---|
| **A draft is a `payloads` row** | Every mechanism that already reads `payloads` — numbering, the content hash, files, the contract, history — works on a draft unchanged. The price: every mechanism that **offers a version to run** must learn to skip one that is not `APPROVED` (§5) |
| **Numbering is deferred to publish** | A partial unique index, `UNIQUE (payload_identity, payload_version) WHERE payload_status != 'DRAFT'`, lets several concurrent drafts share a cosmetic, non-unique version string; the real number is given at publish, under the same lock `PayloadLocalVersioning.addVersion` already takes (§3, §4) |
| **A draft keeps an explicit, active link to the version it was created from** | `payload_based_on`, a self-referential FK (§3), answers "what is this a draft of" for display and "has the base moved since" for staleness, with no cross-model join |
| **Every published version is approved** | Publish and approve are two different actions (§4): publish only assigns the number and opens the review; nothing a draft produces can run before `APPROVED` |
| **Nothing changes by default** | The migration gives *Approve content* to every role that writes today; maker-checker starts when an admin removes it from the authors' roles |

Several decisions carry over unchanged from the spike's §7, written for option E but option-agnostic per its
updated Recommendation: decisions 1, 5, 6, 7, 9, 11, 12, 15, 18, 20 (direct save without a draft, legacy-route
exemption, no test run of a draft, import without `APPROVE`, a revoked Filigran base, several redrafts of a
rejected one, a redraft keeps its base, discarded history kept, scenario import refused whole, the rebase
merge engine). They are referred to below as *decision N*.

## 3. Data model

```mermaid
stateDiagram-v2
  [*] --> DRAFT : create, duplicate, edit (new version), redraft from a rejected one
  DRAFT --> DRAFT : edit, rename, rebase
  DRAFT --> PENDING_APPROVAL : publish (author or approver) — numbers the row, gives it a contract
  PENDING_APPROVAL --> APPROVED : approve
  PENDING_APPROVAL --> NOT_APPROVED : reject, with a reason
  DRAFT --> APPROVED : publish own draft, or direct save (approver) — self-approval
  NOT_APPROVED --> DRAFT : new draft from it, a new row, same base (decision 12)
  DRAFT --> [*] : discard
  NOT_APPROVED --> [*]
  APPROVED --> [*]
```

**On `payloads`**:

| Column | Holds | Existing? |
|---|---|---|
| `payload_status` | Four new values beside the catalogue ones (`UNVERIFIED`, `VERIFIED`, `DEPRECATED`): `DRAFT`, `PENDING_APPROVAL`, `APPROVED`, `NOT_APPROVED` | ✏️ Changed — the column now carries two unrelated meanings (catalogue trust and approval lifecycle); `PayloadStatusComponent` and `threatArsenalStatusUtils` must learn the new values instead of rendering `-` |
| `payload_approved_by`, `payload_approved_at` | Who approved, when | 🆕 |
| `payload_rejection_reason` | Mandatory on reject | 🆕 |
| `payload_based_on` | Self-referential FK, `ON DELETE SET NULL`: the exact version this draft or redraft was created from | 🆕 |
| `payload_version` | Unchanged type, but a `DRAFT` row carries a **cosmetic**, non-unique string (its base's number, or a placeholder for a brand-new payload) until publish | ✏️ Changed, see index below |

Not a new column: **origin** is inferred, not stored (decision, §9 question A3 and spike §9 question 9): a draft
with no `payload_identity` yet and no `payload_base` is `NEW`; one with no identity and a `payload_based_on` is
`DUPLICATE`; one with no identity, a `payload_based_on` **and** a `payload_base` (the Filigran version) is
`CUSTOMIZE`, exactly as `customize` sets `payload_base` today (§1.7); one with an existing `payload_identity` is
`NEW_VERSION`, `payload_based_on` the version edited; an `IMPORT` draft has neither.

**On `payload_identities`**:

| Column | Holds | Existing? |
|---|---|---|
| `payload_identity_latest_version` | Unchanged: the semver-max of every **non-draft** row (so numbering keeps increasing across a rejection) | ✏️ Computation changed, excludes `DRAFT` rows |
| `payload_identity_latest_approved_payload_id` | The newest **`APPROVED`** version: what pickers and the Threat Arsenal card show | 🆕 |

**Index**: `UNIQUE (payload_identity, payload_version)` becomes a **partial** index,
`WHERE payload_status != 'DRAFT'`. Several concurrent drafts can carry the same cosmetic version string; the
constraint only bites once a row is published and gets its real number.

**On `content_changes`**: `content_change_payload_id` (FK to `payloads.payload_id`, `ON DELETE SET NULL`), used
for a `DRAFT_SAVE`, `APPROVE` or `REJECT` row, since several drafts can share the `(contentId, version)` string
their rows are otherwise keyed by. A published row's `SAVE` row keeps using `(contentId, version)` as it does
today, once that pair is unique again.

**No new table, no child table, no join table, no mirror model.**

## 4. Lifecycle, publish and rebase

| Transition | Who | What happens |
|---|---|---|
| Save draft | `MANAGE_` (`CREATE`/`WRITE` on the identity) | Normal save path, `PayloadLocalVersioning`-style: a hashed change still gets its own row (so several named drafts can coexist), but it stays `DRAFT`, keeps a cosmetic version, and its contract is synced as usual |
| Edit, rename, rebase | The author while `DRAFT` | A further edit of the same open draft updates it in place — unlike `main` today, a `DRAFT` row is mutable until publish (`PayloadChangeGuard` grows a `DRAFT` exception, §5) |
| Publish | `APPROVE`, **or** `MANAGE_` + `APPROVE` together for a direct save | Locks the identity, assigns the real number (`PayloadLocalVersioning.addVersion`, excluding `DRAFT` rows from "newest"), writes the `SAVE` history row, status → `PENDING_APPROVAL` |
| Publish own draft / direct save | `APPROVE` | Publish and approve happen as one step: status goes straight to `APPROVED`, recorded as a self-approval (`payload_approved_by = payload_author`) (decision 1) |
| Approve | `APPROVE` | Status → `APPROVED`; `payload_approved_by`/`_at` set; the identity's `latest_approved_payload_id` updated |
| Reject | `APPROVE` | Comment mandatory (`payload_rejection_reason`); status → `NOT_APPROVED`, final |
| New draft from a rejected one | `MANAGE_` or `APPROVE` | A **new** `payloads` row, content deep-copied, `payload_based_on` copied from the rejected row's own base, not the newest version (decision 12); several redrafts of the same rejected row are allowed (decision 11) |
| Discard | The author, while `DRAFT` | Deletes the row (`PayloadDeleteGuard` already permits deleting an unused local row, §5); its `content_changes` rows are kept, `content_change_payload_id` set to null |

**Stale draft**: a `NEW_VERSION` draft whose `payload_based_on` is no longer the identity's newest `APPROVED`
version is refused at publish (`409 DRAFT_STALE`), with the newest version in the response. On `main` today,
publishing from an older version silently loses the newer content (§1.4); this design makes that a refusal
instead.

**Rebase** (decision 20, option-agnostic — shared with the draft spike's §4.9): a three-way merge moves a draft
onto another version of the same identity. Base = `payload_based_on`'s content, target = the version chosen
(the newest `APPROVED` by default), mine = the draft's current content. The engine is **extracted from
`PayloadCustomizationMerge`**, the same one the customized-copy update already uses (§1.7), so the two cannot
drift: it compares every `@Hashed` field, settles related fields as a block, and takes `MergeChoice`
(`KEEP_MINE`, `TAKE_APPLIED`, `EDIT`) per conflict. A `NEW` or `IMPORT` draft has no base and is refused with
`400`. Rebasing rewrites the draft row's content in place and updates `payload_based_on` to the new target.

## 5. Enforcement and write paths

Unlike option E, **every** reader of `payloads` that can offer a version to run must learn to skip a row that is
not `APPROVED`. This is option A's central cost (compared with option E in §11); the table below is the full
list, each one a small, mechanical change to an existing filter:

| Reader on `main` | What it does today | Change for option A |
|---|---|---|
| `InjectorContractSpecification.withLatestInstalledPayload` | One row per identity, `identity.latestVersion`'s contract | Reads `identity.latestApprovedPayloadId` instead |
| `PayloadVersionService.versions()` | Every version row, newest first (inject form's version select, Versions tab) | Excludes `DRAFT` and `PENDING_APPROVAL`; a `NOT_APPROVED` row stays listed (grey, non-selectable), since it is still part of the payload's history |
| `PayloadVersionService.refuseUnlessOtherVersion` | Refuses `VERSION_REVOKED` | Also refuses a new `VERSION_NOT_APPROVED` |
| `PayloadLocalVersioning.addVersion`, numbering | `SemanticVersion.highest` of every version row | Excludes `DRAFT` rows (they carry a cosmetic number, not a real one) |
| `PayloadLatestVersionListener` (`@PreRemove`) | Recomputes `latest_version` as the highest remaining row | Excludes `DRAFT`; also recomputes `latest_approved_payload_id` if the removed row was it |
| `PayloadChangeGuard` (`@PreUpdate`) | Refuses writing a catalogue row | Also refuses an in-place write to a **non-`DRAFT`** local row (publish, approve and reject go through dedicated service methods, not a plain save); gains the inverse exception: a `DRAFT` row **may** be updated in place, which `main` never allows a version row to be today |
| `PayloadDeleteGuard` (`@PreRemove`) | Refuses deleting a catalogue or in-use row | Unchanged: a `DRAFT` is never in use, so discarding one already works |
| Launch check, executor, implant fetch (`PayloadRevocationService`, §1.8) | Refuse a revoked version | A new `PayloadApprovalService`, read at the same three points, refuses a non-`APPROVED` version the same way a revoked one is refused today |
| Threat Arsenal search, catalogue matching, export | List / match contracts | Filtered the same way as the picker above |

**Payloads that exist before the feature** are all `APPROVED` by the migration (Task 0): no version anyone runs
today changes behaviour.

**At write time**, every path that creates or changes a version requires `APPROVE`, or produces a `DRAFT`:

| Path | With `APPROVE` | Without `APPROVE` |
|---|---|---|
| Threat Arsenal create / update / duplicate | Publishes straight to `APPROVED`, as today | Saves as `DRAFT` (`MANAGE_` only); the UI offers **Save draft**, never a direct publish |
| Customize a catalogue payload | Publishes, as today | `CUSTOMIZE` draft, refused while its Filigran base is revoked, as `customize` is today |
| Update a customized copy's base | Publishes, as today | The merge result becomes a `NEW_VERSION` draft of the copy |
| Threat Arsenal import | Publishes, as today | `IMPORT` draft, `payload_status = DRAFT`, returned instead of the action (decision 7) |
| Scenario import with embedded payloads | Publishes unmatched payloads, as today | Matched payloads reused as today; any unmatched one refuses the **whole** import, listing the payloads to publish first (decision 18) |
| Legacy `/api/payloads` (client-python) | Unchanged | Unchanged: a known bypass, kept for now (decision 5) |
| Catalogue install, collector upsert, starter packs, migrations | Unchanged: trusted or system paths, created `APPROVED` | Unchanged |

**Guards, as tests**: an architecture test that every public method writing a `payloads` row through
`PayloadLocalVersioning`, `PayloadCreationService` or `PayloadUpsertService` is reached only from an endpoint
carrying `APPROVE` or a system path, or produces a `DRAFT`-status row; the legacy routes are listed as a named
exception.

**Feature flag** `PAYLOAD_APPROVAL` (`PreviewFeature`): the "`APPROVE` required to publish" gate stays off until
the draft UI ships. The capability and its migration (Task 0) ship without the flag, changing nothing while every
writer holds `APPROVE`.

## 6. API and RBAC

**Capability**, same as option E would have needed (Task 0, [#9798](https://github.com/OpenAEV-Platform/openaev/issues/9798)):

| Capability | Parent | Action | Meaning |
|---|---|---|---|
| `ACCESS_THREAT_ARSENALS` | — | READ, SEARCH | See every status, including drafts and rejected versions (decision 4) |
| `MANAGE_THREAT_ARSENALS` | `ACCESS_` | WRITE, CREATE, DUPLICATE | Save, edit, rebase and discard a `DRAFT` |
| `APPROVE_THREAT_ARSENALS` 🆕 | `ACCESS_` | APPROVE 🆕 | Publish, approve, reject; with `MANAGE_`, save directly to `APPROVED` |

- Built like `REVOKE_THREAT_ARSENALS`, under `ACCESS_`, not `MANAGE_`: `Capability.resolveWithParents` would
  otherwise tick *Manage* with *Approve content*. A pure reviewer role is possible.
- Capability-only: no per-resource grant gives `APPROVE`. Per-resource `THREAT_ARSENAL` grants on an identity
  still decide which payloads an author may draft.
- Migration: every tenant role holding `MANAGE_` or `DELETE_THREAT_ARSENALS` gets `APPROVE_` (and `ACCESS_` if
  missing). Platform roles untouched, idempotent.

**Routes**, added to the existing tenant Threat Arsenal API (`…/threat-arsenal/{actionId}/…`, §1.11): no new
aggregate, since a draft is a payload.

| Route | Right | Purpose |
|---|---|---|
| existing `POST`, `PUT /threat_arsenals[/{actionId}]`, `/duplicate`, customize, import | `MANAGE_` only (flag on) → saves `DRAFT`; `+ APPROVE` → publishes straight to `APPROVED` | Create / edit, as today |
| `PUT …/threat-arsenal/{actionId}` while `DRAFT` | `MANAGE_` (author) or `APPROVE` | Edit, rename, rebase an open draft in place |
| `POST …/threat-arsenal/{actionId}/publish` | `APPROVE` | Number the row, status → `PENDING_APPROVAL` |
| `POST …/threat-arsenal/{actionId}/approve` | `APPROVE` | Status → `APPROVED` |
| `POST …/threat-arsenal/{actionId}/reject` | `APPROVE` | Reason mandatory, status → `NOT_APPROVED` |
| `POST …/threat-arsenal/{actionId}/redraft` | `MANAGE_` or `APPROVE` | New `DRAFT` row from a `NOT_APPROVED` one |
| `GET`, `POST …/threat-arsenal/{actionId}/rebase` | `MANAGE_` (author) or `APPROVE` | Rebase preview, then apply |
| `DELETE …/threat-arsenal/{actionId}` while `DRAFT` | `MANAGE_` (author) or `APPROVE` | Discard |
| existing `POST …/threat_arsenals/search` | `ACCESS_` | Gains a `payload_status` facet: "my drafts", "waiting for review", "rejected" |

**DTOs**: the existing `ThreatArsenalActionUpdateInput` / `…FullOutput` are reused unchanged — a draft is not a
new shape, only a new `payload_status` value and the new `payload_based_on` / approval fields on the output.
Never the entity, never `tenant_id`; the tenant is resolved in the API and passed to the services.

## 7. History and notifications

**History**: `content_changes` is reused, no second table, no second key.

- New actions, none of which makes a version (`madeVersion()` false): `DRAFT_SAVE` (every explicit save while
  `DRAFT`, so drafts show up in the history as they are written, not only at publish), `APPROVE`, `REJECT` (with
  its comment), `DRAFT_REBASE`, `DRAFT_DISCARD`. A `DRAFT_SAVE`, `APPROVE` or `REJECT` row is found by
  `content_change_payload_id`, since several drafts can share the cosmetic version string their row would
  otherwise be keyed by (§3).
- **Publish** keeps writing the existing `SAVE` row (`madeVersion()` true): nothing changes there, since publish
  is exactly `PayloadLocalVersioning.addVersion` running under the identity lock.
- Discarding a draft keeps its `content_changes` rows, `content_change_payload_id` set to null (mirrors decision
  15 of the spike, option-agnostic).
- The History tab gains a "versions / drafts / all" filter and shows `DRAFT_SAVE`/`APPROVE`/`REJECT` rows
  alongside `SAVE`.

**Notifications**: reuses the existing `PAYLOAD` trigger, new semantic event types rather than the generic
`CREATE`/`UPDATE` (shared, option-agnostic, with the spike's §4.7/§4.8):

| Event | Sent on |
|---|---|
| `DRAFT_SUBMITTED` | Publish (status → `PENDING_APPROVAL`) |
| `DRAFT_REJECTED` | Reject, with the comment |
| `DRAFT_PUBLISHED` | Approve |

- Sent after commit, like revocations.
- **Prerequisite on `main`**: the recipient check of every `PAYLOAD` event reads the deprecated
  `ACCESS_PAYLOADS`, which no role holds since migration V5_09, so only admins and `BYPASS` holders receive
  payload notifications today (to confirm with a test). Fixed first, by checking payload events on the threat
  arsenal right.

## 8. Frontend

Paths under `openaev-front/src/admin/components/threat_arsenal/`.

| Where | Author (A) | Approver (B) |
|---|---|---|
| Action form | **Save draft** | **Save draft**, **Publish** (goes straight to `APPROVED`) |
| Action drawer | Status chip (`DRAFT`, `PENDING_APPROVAL`, `APPROVED`, `NOT_APPROVED`); **Publish** on an open draft; **New draft from this one** on a `NOT_APPROVED` row | Same, plus **Approve**, **Reject** with a reason |
| Versions tab | Only `APPROVED` versions selectable; a `NOT_APPROVED` version shows, greyed, in the history context only (§5) | Same, plus "waiting for review" facet and counter |
| Rebase dialog | **Update from another version** on an open draft, and on `409 DRAFT_STALE` | Same |
| Delete payload dialog | "This payload has 3 drafts (1 waiting for review). They will be deleted with it." | Same |
| History tab | `DRAFT_SAVE`/`APPROVE`/`REJECT` rows, filter versions / drafts / all | Same |

- `PayloadStatusComponent` and `threatArsenalStatusUtils` gain the four new `payload_status` values; an unknown
  value still renders `-`, with no error, as today.
- Gating with the CASL ability on the new `APPROVE` action and the `PAYLOAD_APPROVAL` flag; the server stays the
  authority. Types come from `yarn generate-types-from-api`.
- No new picker component: the version select of the inject form and the Versions tab reuse their existing
  components, only their query changes (§5).

## 9. Out of scope and open questions

**Out of scope**: the approval on the factory side (reviewed pull requests, `release_approver`, §1); a tenant
setting requiring a second approver; test runs of a draft (decision 6, kept from the spike); gating the legacy
`/api/payloads` routes (decision 5).

**The questions raised in §1**, with the answer this design gives:

| # | Question | Answer | Status |
|---|---|---|---|
| 1 | Does a tenant still approve **catalogue versions**, or trust the Filigran release? | Trusted: a catalogue install is created `APPROVED`, no draft (§5). A tenant controls them by customizing, which goes through a draft | Proposed, to confirm with product |
| 2 | Should the platform **store the factory approvals**? | Not needed by this design | Out of scope |
| 3 | What happens to an approval when a **local version is saved in place**? | A `DRAFT` row may be updated in place (§5); any non-`DRAFT` row is never updated in place — a change always opens a new `DRAFT` | Answered |
| 4 | Which rule applies to **collector payloads**? | Trusted service account, created `APPROVED`, no draft, as #9841 already does | Proposed, to confirm with product |
| 5 | Does the approval of a **customized copy** depend on its Filigran base? | Publishing a `CUSTOMIZE` draft follows `customize`: refused while the base is revoked | Answered |
| 6 | "Not approved" as a refusal reason in `PayloadRevocationService.refusal`, or its own service? | Its own service, `PayloadApprovalService`, read at the same three points (§5), to keep revocation and approval independently testable | Answered |
| 7 | Is **`payload_status`** reused for approval? | Yes, extended with four new values (§3) — the trade-off this design takes, see §11 | Answered |
| 8 | Which parts of the **prototype** are kept? | See [prototype-review.md](./prototype-review.md) §5 | Answered |

**Logged for product** (from the [draft spike](./draft-entity-spike.md) §3, option A specifically — numbers are
taken at publish, not reserved until approval, so the spike's decisions 7/11/12 do not transfer as directly as
the option-agnostic ones above do):

| # | Question |
|---|---|
| A1 | Can a draft be created from a `NOT_APPROVED` payload? |
| A2 | How is the version managed when drafting from an older version, or from a rejected one? |
| A3 | When duplicating an `APPROVED` payload, does the copy start as a `DRAFT`, or go straight to `PENDING_APPROVAL`? |
| A4 | Does an approver need an explicit **"Copy as draft"** choice on duplicate, separate from the one-click duplicate that publishes straight to `APPROVED` (§5, §8)? Every other write path gives an approver a **Save draft** option alongside publishing directly; duplicate today does not |

---

## 11. Option E in detail (considered, not chosen)

Before Johanah Lekeu's branch `approval-path-same-table` (`098214cb23`) worked out option A in full, this
document's chosen design was **option E**: a draft in its own typed tables, mirroring `payloads`, with no
version number and no injector contract — "a draft cannot run, by construction." The full design is kept below
as the record of the alternative; §§2–9 above describe what is built instead.

**Why not option E**: a mirror model is a second schema to keep in step with `payloads` forever — a reflection
test, a migration rule checked in review (§11.2), a mapper, a merge engine duplicated in spirit if not in code.
Option A's cost is the opposite shape: no second schema, but a list of readers that must learn to skip a
non-`APPROVED` row. That list turned out to be short and enumerable (§5), and every one of its entries was
already a point revocation enforces today — so the list does not grow on its own the way a mirror model's
upkeep does. The table below is option A's own cost table, read as the case for option E:

| Option A's design (§2–§9 above) | Cost on `main` | Option E (this section) |
|---|---|---|
| Four new `payload_status` values, `DRAFT` → `PENDING_APPROVAL` → `APPROVED` / `NOT_APPROVED`, beside the catalogue ones | `payload_status` gets two meanings; `PayloadStatusComponent` and `threatArsenalStatusUtils` render the new values as `-` until updated | `payload_status` unchanged; drafts have `draft_status` |
| A draft row keeps its base's number; the unique index becomes `UNIQUE (payload_identity, payload_version) WHERE payload_status != 'DRAFT'`; the real number is given at publish, under the identity lock | A migration on `payloads`; every reader of a version by number must skip drafts | No cosmetic number, no index change |
| Editing anything but a `DRAFT` opens a new draft row; `PayloadChangeGuard` refuses an in-place write to a non-draft local row | A new rule in a guard every save goes through | Nothing is written to `payloads` before publish |
| `payload_identities.latest_approved_payload_id` beside `latest_version`; `payload_approved_by`, `_at`, `payload_rejection_reason` flat on `payloads` | Two "latest" pointers, `PayloadLatestVersionListener` recomputes both | One pointer; the review state is on the draft |
| Filters added to `withLatestInstalledPayload`, `versions()`, `refuseUnlessOtherVersion` (new `VERSION_NOT_APPROVED`), numbering, and a `PayloadApprovalService` read at the launch check, the executor and the implant fetch | One forgotten reader lets an unapproved row run; the draft row also gets a contract | None of these readers changes (§5 of this document, read in reverse) |
| `NOT_APPROVED` final; fixing it drafts again from the latest approved version | The fix loses the rejected content and its link | `REJECTED` final too; a redraft copies the rejected draft, keeps its base and links it (decision 12) |
| Several concurrent drafts, first published wins, no merge | The second publish drops the changes of the first, with no warning | `409 DRAFT_STALE` and a rebase (§11.3) |
| Every draft save logged (`DRAFT_SAVE`), with a payload FK on `content_changes` | One history row per draft save | Draft edits not logged (decision 14); FK to the draft (§11.6) |
| New `MANUAL` payloads start `DRAFT`, not the status sent at create | Changes today's behaviour for every author | Unchanged until an admin removes `APPROVE` from a role (§11.1) |
| Routes under `…/threat-arsenal/{actionId}/publish`, `/approve`, `/reject`, `/discard`, capability `APPROVE_THREAT_ARSENALS` | — | Same capability; routes under `/api/threat_arsenals/drafts` |

### 11.1 Goal and principles

**Need**: maker-checker on Threat Arsenal content. An **author** (user A) creates payloads and drafts new versions
but cannot make anything runnable. An **approver** (user B, *Approve content* right) publishes: A's drafts after
review, their own drafts, or a version saved directly with no draft at all.

**Design**: a draft lives in its **own typed tables** that mirror `payloads`, with no version number and no
injector contract. Publishing a draft maps it to the save input and runs the save path of `main`, as the
approver.

| Principle | Consequence |
|---|---|
| **A draft cannot run, by construction** | No `payloads` row, no contract: the executor, launch checks, implant fetch, pickers and exports never see a draft. No reader of `payloads` changes |
| **Every version is approved** | A version exists only because someone holding `APPROVE` published it. There is no "unapproved version" state to enforce at run time |
| **`main`'s versioning stays as it is** | Numbering, content hash, contract sync, grants and `SAVE` history happen at publish, through the existing services |
| **A draft speaks the action's language** | Its content goes in and out as `ThreatArsenalActionUpdateInput` / `ThreatArsenalActionFullOutput`, so the form, overview, diff and history of the frontend take a draft with no adapter ([reuse-api-ui.md](./reuse-api-ui.md)) |
| **Nothing changes by default** | The migration gives *Approve content* to every role that writes today; maker-checker starts when an admin removes it from the authors' roles |

The 21 decisions behind this design are in the spike's §7 and are referred to below as *decision N*.

### 11.2 Data model

```mermaid
erDiagram
  payload_identities ||--o{ payloads : "versions"
  payload_identities ||--o{ payload_drafts : "drafts of"
  payloads ||--o{ payload_drafts : "copied from"
  payloads ||--o| payload_drafts : "published as"
  payload_drafts ||--o{ payload_drafts : "redrafted from a rejected one"
  payload_drafts |o--o{ content_changes : "history events"
  users ||--o{ payload_drafts : "author, reviewer"
  documents ||--o{ payload_drafts : "executable, file drop"
  payload_drafts ||--o{ payload_draft_detection_remediations : ""
  payload_drafts ||--o{ payload_draft_output_parsers : ""
  payload_draft_output_parsers ||--o{ payload_draft_contract_output_elements : ""
  payload_draft_contract_output_elements ||--o{ payload_draft_regex_groups : ""
  payload_drafts }o--o{ tags : "payload_drafts_tags"
  payload_drafts }o--o{ attack_patterns : "payload_drafts_attack_patterns"
  payload_drafts }o--o{ domains : "payload_drafts_domains"

  payload_drafts {
    varchar payload_draft_id PK
    varchar tenant_id "not null"
    varchar payload_type "discriminator, as on payloads"
    varchar payload_name "content columns: same names, types, NOT NULL as payloads"
    varchar draft_identity FK "null until publish for a new payload, ON DELETE CASCADE"
    varchar draft_origin "NEW, NEW_VERSION, DUPLICATE, CUSTOMIZE, IMPORT"
    varchar draft_copied_from FK "exact version copied, ON DELETE SET NULL"
    varchar draft_copied_from_version "its number, kept if the row goes"
    text draft_copied_from_content_hash "its hash at copy time"
    varchar draft_name "not null, not unique"
    varchar draft_status "DRAFT, SUBMITTED, REJECTED, PUBLISHED"
    varchar draft_author FK
    varchar draft_reviewer FK
    text draft_review_comment "mandatory on reject"
    varchar draft_published_payload FK
    varchar draft_rejected_from FK
    timestamptz draft_created_at
    timestamptz draft_updated_at
    timestamptz draft_submitted_at
    timestamptz draft_reviewed_at
  }
```

The full column list is in the spike, §4.1.

- **Content columns** copy `payloads` and its 6 subclasses (single table, discriminator `payload_type`) with the
  **same names, types and constraints**, `NOT NULL` included: a draft is always complete (decision 8). Only the
  draft's own state has a `draft_` prefix.
- **Not mirrored**, because they belong to a version or an identity: `payload_version`, `payload_content_hash`,
  `payload_status`, `payload_identity`, `payload_base`, grants, origin columns.
- **Child tables** mirror detection remediations and the three levels of output parsers, `ON DELETE CASCADE`.
- **Tags, attack patterns, domains** sit on the injector contract of a version; a draft has none, so it gets three
  join tables. Real FKs: a deleted tag or document is caught by the database, not at publish.
- **8 tenant tables** (`payload_drafts`, 4 child tables, 3 join tables), all through the `add-tenant-table` skill:
  `TenantBase`, scoped entrypoints, statement inspector, two-tenant isolation test.
- **`content_changes`** gains `content_change_draft` (FK, `ON DELETE SET NULL`), `content_change_draft_name`,
  `content_change_comment`, and its version column becomes nullable (§7).
- **No change to `payloads`.**

**Java model**: `PayloadDraft` and its subclasses (`CommandDraft`, `ExecutableDraft`…) are an **independent copy**
of `Payload`, not a shared superclass (decision 0). Two guards keep them in step:

- a **reflection test** that fails when a content field of `Payload`, a subclass or a child entity has no
  counterpart on the draft model and in `PayloadDraftMapper`;
- a **migration rule**, checked in review (decision 13): a migration that changes a content column of `payloads`
  or its child tables changes the same column on the draft tables in the same file. The rule goes in
  `migration.instructions.md`.

**Where a draft comes from**: the draft always pinpoints the version it was copied from.

| `draft_origin` | Started by | `draft_identity` | `draft_copied_from` | At publish |
|---|---|---|---|---|
| `NEW` | Create a payload | null | null | Identity and `1.0.0` created |
| `NEW_VERSION` | Edit a payload (any version) | the payload's identity | the version edited | New version of the identity, stale check (§4) |
| `DUPLICATE` | Duplicate a payload | null | the version duplicated | New identity `1.0.0` |
| `CUSTOMIZE` | Customize a catalogue payload | null | the Filigran version | `customize`, new identity with `payload_base` |
| `IMPORT` | Threat Arsenal import without `APPROVE` (decision 7) | null | null | As `NEW` |

**Name**: a label for people, never content, never hashed or copied into the version. Required, not unique
(decision 17), with a default per origin ("Draft from v1.1.0", "Copy of *X* v1.1.0", "*X* (Import)"…) and
renamable at any time.

**Retention**: `PUBLISHED` and `REJECTED` drafts are the review record and are kept (decision 19); only a `DRAFT`
(never submitted, or withdrawn) can be deleted by hand. Deleting a payload deletes all its drafts, after a
confirmation in the UI (decision 10).

### 11.3 Lifecycle, publish and rebase

```mermaid
stateDiagram-v2
  [*] --> DRAFT : save draft
  DRAFT --> DRAFT : edit, rename, rebase
  DRAFT --> SUBMITTED : submit (author)
  SUBMITTED --> SUBMITTED : edit, rename, rebase (approver)
  SUBMITTED --> DRAFT : withdraw (author)
  SUBMITTED --> PUBLISHED : approve and publish (approver)
  SUBMITTED --> REJECTED : reject with a reason (approver)
  DRAFT --> PUBLISHED : publish own draft (approver)
  REJECTED --> DRAFT : new draft from it, a new row
  DRAFT --> [*] : delete
  REJECTED --> [*]
  PUBLISHED --> [*]
```

| Transition | Who | Rule |
|---|---|---|
| Save draft | `CREATE`, or `WRITE` on the identity | Full validation of a direct save, at every save (decision 8). Nothing written to `payloads` |
| Edit, rebase | The author while `DRAFT`; an approver while `DRAFT` or `SUBMITTED` | A submitted draft is frozen for its author until withdrawn |
| Rename | The author or an approver, while `DRAFT` or `SUBMITTED` | Name only |
| Submit, withdraw | The author | No new validation at submit |
| Approve and publish | `APPROVE` | Runs the save path of `main` as the approver (below) |
| Publish own draft | `APPROVE` | Allowed (decision 1), recorded as a self-approval (`author = reviewer`) |
| Reject | `APPROVE` | Comment mandatory. A rejected draft is final |
| New draft from a rejected one | `WRITE` (or `CREATE`) or `APPROVE` | New row, content deep-copied, same base as the rejected draft (decision 12), linked by `draft_rejected_from`. Several allowed (decision 11) |
| Direct save, no draft | `CREATE` / `WRITE` **and** `APPROVE` | The save path of `main`, no draft row (decision 1) |

**Publish**:

```mermaid
sequenceDiagram
  actor B as Approver
  participant API as ThreatArsenalDraftApi
  participant DS as PayloadDraftService
  participant M as PayloadDraftMapper
  participant TS as ThreatArsenalService or PayloadCustomizationService
  participant DB as payloads, contracts, content_changes

  B->>API: POST /api/threat_arsenals/drafts/{draftId}/publish
  API->>DS: publish(tenant, draftId, reviewer)
  DS->>DS: NEW_VERSION only, lock the identity, then stale check
  Note over DS: copied_from still the newest version, and its content hash unchanged?
  alt stale
    DS-->>API: 409 DRAFT_STALE, with the newest version
  else up to date
    DS->>M: draft to ThreatArsenalActionUpdateInput or create input
    DS->>TS: update, create or customize, as the approver
    TS->>DB: version row, contract, SAVE row
    DS->>DS: PUBLISHED, reviewer, published payload, SAVE row linked to the draft
    DS-->>API: the new version
  end
```

- The version's author is the drafter, the publisher is the draft's reviewer and the user of the `SAVE` row
  (decision 3).
- A draft with only `@NotHashed` changes updates the copied-from row in place, as a direct save does on `main`.
  That save writes no history row on `main` (§1.10), so `PayloadDraftService` records the publish itself (§7).
- A `CUSTOMIZE` draft is refused while its Filigran base is revoked, as `customize` is today (decision 9).
- **Stale draft**: a `NEW_VERSION` draft whose base is no longer the newest version gets `409 DRAFT_STALE`, and the
  UI offers a rebase. On `main`, saving from an older version silently loses the newer content.

**Rebase** (decision 20): a three-way merge moves a draft onto another version of the same payload. Base = the
version the draft was copied from, target = the version chosen (the newest by default), mine = the draft.

```mermaid
sequenceDiagram
  actor U as Author or approver
  participant API as ThreatArsenalDraftApi
  participant RS as PayloadDraftRebaseService
  participant E as PayloadMergeEngine

  U->>API: GET .../drafts/{draftId}/rebase?target=...
  API->>RS: preview
  RS->>E: compare base, target, candidate built from the draft
  E-->>RS: per field and block, TAKE_APPLIED, KEEP_MINE or CONFLICT
  RS-->>U: preview and draft_updated_at, nothing written
  U->>API: POST .../drafts/{draftId}/rebase with target, choices, edits, draft_updated_at
  API->>RS: apply
  RS->>RS: 409 if the draft changed, 400 if a conflict has no choice
  RS->>RS: rewrite content and child rows, base columns := target, DRAFT_REBASE row
  RS-->>U: the rebased draft
```

- The engine is **extracted from `PayloadCustomizationMerge`** and shared with the customized-copy update, so the
  two cannot drift. It compares every `@Hashed` key of the canonical tree plus the mirrored `@NotHashed` fields,
  settles fields that belong together as blocks, and takes `MergeChoice` (`KEEP_MINE`, `TAKE_APPLIED`, `EDIT`).
- Targets: any other version of the same identity (`NEW_VERSION`), of the duplicated payload (`DUPLICATE`), or a
  non-revoked Filigran version (`CUSTOMIZE`). `NEW` and `IMPORT` drafts have no base and are refused with `400`.
- A deleted base falls back to a two-way comparison, every difference being a conflict.

### 11.4 Enforcement and write paths

**At run time: nothing new.** A draft has no `payloads` row and no contract. The prototype's approval gate, read at
about ten places, is not needed.

With option A, every reader of `payloads` listed in §5 has to skip draft rows. With option E, none changes:

| Reader on `main` | What it does | Option E |
|---|---|---|
| `InjectorContractSpecification.withLatestInstalledPayload` | The one row per identity offered when creating an inject | No change: a draft has no contract |
| `PayloadVersionService.versions()`, `refuseUnlessOtherVersion` | The version select of the inject form, the Versions tab, move and upgrade (only `VERSION_REVOKED` refused) | No change: a draft is not a version |
| `PayloadLocalVersioning.addVersion` | Numbers after `SemanticVersion.highest` of every version | No change: a draft takes a number only at publish, through this path |
| `payloads` unique `(payload_identity, payload_version)` | One row per number | No change: no partial index, no cosmetic number |
| `PayloadLatestVersionListener` (`@PreRemove`) | Recomputes `latest_version` | No change |
| `PayloadChangeGuard`, `PayloadDeleteGuard` | Refuse writing a catalogue row, deleting a used one | No change: a draft is deleted through its own route (§6) |
| Launch check, executor, implant fetch (§1.8) | Read `PayloadRevocationService` | No change: no inject can point to a draft |

**Payloads that exist before the feature** stay runnable: they are versions, and every version is trusted. No
migration touches the existing rows.

**At write time**, every path that creates or changes a version requires `APPROVE` or goes through a draft:

| Path | With `APPROVE` | Without `APPROVE` |
|---|---|---|
| Threat Arsenal create / update / duplicate | Publishes, as today | Refused (`403`). The UI never sends it: it offers **Save draft**, which makes a `NEW` / `NEW_VERSION` / `DUPLICATE` draft |
| Customize a catalogue payload | Publishes, as today | `CUSTOMIZE` draft |
| Update a customized copy's base | Publishes, as today | The merge result becomes a `NEW_VERSION` draft of the copy, based on its current version |
| Threat Arsenal import | Publishes, as today | `IMPORT` draft, returned instead of the action |
| Scenario import with embedded payloads | Publishes unmatched payloads, as today | Matched payloads reused as today; any unmatched one refuses the **whole** import, listing the payloads to publish first (decision 18) |
| Legacy `/api/payloads` (client-python) | Unchanged | Unchanged: a known bypass, kept for now (decision 5) |
| Catalogue install, collector upsert, starter packs, migrations | Unchanged: trusted or system paths | Unchanged |

**Guards**, as tests:

- an **architecture test**: every public method that writes a `payloads` row through `PayloadLocalVersioning`,
  `PayloadCreationService` or `PayloadUpsertService` is reached only from an endpoint carrying `APPROVE` or a system
  path. The legacy routes are listed as an exception, so the test names the bypass;
- the **mirror sync test** (§11.2).

**Feature flag** `PAYLOAD_APPROVAL` (`PreviewFeature`): the draft routes and the "`APPROVE` required" gate on the
existing write paths stay off until the draft UI ships. Without it, an author whose role lacks `APPROVE` would get
`403` on save before a draft can be saved. The capability and its migration (Task 0) ship without the flag: they
change nothing while every writer holds `APPROVE`.

### 11.5 API and RBAC

**Capability** (Task 0, [#9798](https://github.com/OpenAEV-Platform/openaev/issues/9798)):

| Capability | Parent | Action | Meaning |
|---|---|---|---|
| `ACCESS_THREAT_ARSENALS` | — | READ, SEARCH | See published versions and every draft (decision 4) |
| `MANAGE_THREAT_ARSENALS` | `ACCESS_` | WRITE, CREATE, DUPLICATE | Write drafts: create, edit, submit, withdraw, delete own drafts |
| `APPROVE_THREAT_ARSENALS` 🆕 | `ACCESS_` | APPROVE 🆕 | Publish, reject, edit a draft in review; with `MANAGE_`, save directly |

- Built like `REVOKE_THREAT_ARSENALS`, but under `ACCESS_`, not `MANAGE_`: `Capability.resolveWithParents` would
  otherwise tick *Manage* with *Approve content*. A pure reviewer role is possible.
- Capability-only: no per-resource grant gives `APPROVE`. Per-resource grants on an identity still decide which
  payloads an author may draft. `BYPASS` covers it; the default *Manager* role includes it.
- Migration: every tenant role holding `MANAGE_` or `DELETE_THREAT_ARSENALS` gets `APPROVE_` (and `ACCESS_` if
  missing). Platform roles untouched, idempotent.

**Routes**, new package `io.openaev.api.threat_arsenal.draft`, under `/api/threat_arsenals` (and its tenant form):

| Route | Right | Purpose |
|---|---|---|
| `POST /drafts` | CREATE | Draft of a new payload |
| `POST /{actionId}/drafts` | WRITE on `actionId` | Draft of a new version |
| `GET /{actionId}/drafts` | READ on `actionId` | Drafts of a payload |
| `POST /drafts/search` | SEARCH | Review queue, my drafts, by payload or status |
| `GET /drafts/{draftId}` | READ | Draft content |
| `GET /drafts/{draftId}/changes` | READ | Diff against its base and the bump it will make |
| `PUT /drafts/{draftId}` | WRITE (author) or APPROVE | Edit content and name |
| `PUT /drafts/{draftId}/name` | WRITE (author) or APPROVE | Rename only |
| `GET`, `POST /drafts/{draftId}/rebase` | READ, then WRITE (author) or APPROVE | Rebase preview, then apply |
| `POST /drafts/{draftId}/submit`, `/withdraw` | WRITE (author) | Review hand-off |
| `POST /drafts/{draftId}/publish`, `/reject` | APPROVE | Review outcome |
| `POST /drafts/{draftId}/redraft` | WRITE (or CREATE) or APPROVE | New draft from a rejected one |
| `DELETE /drafts/{draftId}` | WRITE (author) or APPROVE | Delete an open draft |
| existing `POST`, `PUT /threat_arsenals[/{actionId}]`, `/duplicate`, customize, import | + APPROVE (flag on) | Direct save, as today |

**DTOs**: `PayloadDraftInput { draft_name, draft_content: ThreatArsenalActionUpdateInput }` (create input for a new
payload) and `PayloadDraftOutput { draft_* state, draft_copied_from_action_id, draft_content:
ThreatArsenalActionFullOutput }`. The changes endpoint returns the existing `PayloadVersionChangeOutput` plus the
bump; the rebase endpoints reuse `PayloadCustomizationUpdateOutput` / `…Input` with a wider field set and an edits
map. Never the entity, never `tenant_id`; the tenant is resolved in the API and passed to the services.

**Backend components**:

```mermaid
classDiagram
  class ThreatArsenalDraftApi
  class PayloadDraftService {
    +create()
    +edit()
    +rename()
    +submit()
    +withdraw()
    +publish()
    +reject()
    +redraft()
    +delete()
  }
  class PayloadDraftRebaseService {
    +preview()
    +apply()
  }
  class PayloadDraftMapper {
    +fromVersion()
    +toUpdateInput()
    +toCreateInput()
    +toCandidate()
  }
  class ThreatArsenalActionValidator
  class PayloadMergeEngine
  class PayloadCustomizationMerge
  class PayloadDraftNotificationListener
  class PayloadDraftRepository
  class ThreatArsenalService
  class PayloadCustomizationService
  class PayloadCreationService
  class ContentChangePublisher
  class ContentNotifier

  ThreatArsenalDraftApi --> PayloadDraftService
  ThreatArsenalDraftApi --> PayloadDraftRebaseService
  PayloadDraftService --> PayloadDraftRepository
  PayloadDraftService --> PayloadDraftMapper
  PayloadDraftService --> ThreatArsenalActionValidator
  PayloadDraftService --> ThreatArsenalService : publish
  PayloadDraftService --> PayloadCustomizationService : publish CUSTOMIZE
  PayloadDraftService --> ContentChangePublisher : DRAFT_* rows
  PayloadDraftRebaseService --> PayloadMergeEngine
  PayloadCustomizationMerge --> PayloadMergeEngine
  PayloadDraftMapper --> PayloadCreationService : transient Payload
  ThreatArsenalService --> ThreatArsenalActionValidator
  PayloadDraftNotificationListener --> ContentNotifier
```

- **The bridge**: `PayloadDraftMapper.toCandidate` builds an **unsaved** `Payload` through
  `PayloadCreationService.toPayload`, so validation, `PayloadChangeKind` (diff and bump), the full-output mapper and
  the merge engine take a draft with no change ([reuse-api-ui.md](./reuse-api-ui.md) §1).
- **Extracted from existing code**, then shared: `ThreatArsenalActionValidator` (private checks of
  `ThreatArsenalService` today, plus the missing `@Valid` on arguments and prerequisites) and `PayloadMergeEngine`
  (from `PayloadCustomizationMerge`).

### 11.6 History and notifications

**History**: `content_changes` is reused, no second table.

- New actions, none of which makes a version (`ContentChange.Action.madeVersion()` false): `DRAFT_CREATE`,
  `DRAFT_SUBMIT`, `DRAFT_WITHDRAW`, `DRAFT_REJECT` (with its comment), `DRAFT_REDRAFT`, `DRAFT_REBASE`,
  `DRAFT_RENAME`, `DRAFT_DISCARD`, `DRAFT_PUBLISH` (below). Edits are not recorded (decision 14). A draft's rows
  are found by `content_change_draft`, never by `(contentId, version)`: several drafts share the version they were
  copied from.
- Publishing writes the existing `SAVE` row with `content_change_draft` set: "B published v1.2.0 from *Fix
  timeout* (drafted by A)". A direct save writes it with no draft, as today.
- **Publish in place**: a draft with only `@NotHashed` changes makes no version, and `main` records no in-place
  save (§1.10). `PayloadDraftService` then writes a `DRAFT_PUBLISH` row naming the version updated, so the review
  outcome is kept. The version diff skips it, since that version already has its `SAVE` row. A direct save in place
  stays unrecorded, as today.
- A draft of a new payload has no identity until publish, and history rows are never updated: the payload history
  query reads rows by identity **and** rows linked to a draft of that identity, in one paginated query. The whole
  story then shows on the payload the draft became. Discarded drafts keep their rows (decision 15); copies do not
  show in the source's history (decision 16).
- The History tab gains draft rows, a row with no version, and a "versions / drafts / all" filter.

**Notifications**: draft events are semantic events on the existing `PAYLOAD` trigger. A draft is not a `Payload`,
so its saves never send the generic `CREATE` / `UPDATE`.

| Event | Sent on |
|---|---|
| `DRAFT_CREATED` | New draft, redraft |
| `DRAFT_UPDATED` | Explicit save, rename, rebase |
| `DRAFT_SUBMITTED` | Submit |
| `DRAFT_REJECTED` | Reject, with the comment |
| `DRAFT_PUBLISHED` | Approve and publish |

- Sent after commit by a `PayloadDraftNotificationListener` through `ContentNotifier`, like revocations.
- Carries the base version id for a `NEW_VERSION` draft (reaches every kind of trigger), the draft id otherwise
  (unfiltered triggers only), the new version id once published.
- Recipients subscribe; nobody is notified by default.
- **Prerequisite on `main`**: the recipient check of every `PAYLOAD` event reads the deprecated `ACCESS_PAYLOADS`,
  which no role holds since migration V5_09, so only admins and `BYPASS` holders receive payload notifications today
  (read in code, to confirm with a test). It is fixed first, by checking payload events on the threat arsenal right.
- The notification link opens the draft for `DRAFT_*` events, built from the event type.

Details and edge cases: spike §4.7 and §4.8.

### 11.7 Frontend

Paths under `openaev-front/src/admin/components/threat_arsenal/`. Component by component reuse:
[reuse-api-ui.md](./reuse-api-ui.md) §3.

| Where | Author (A) | Approver (B) |
|---|---|---|
| Action form | **Save draft**, **Submit for review** | **Save draft**, **Publish** |
| Action drawer, new **Drafts** tab | Drafts with name, status chip, "copied from vX", author, date; Rename, Delete, Edit; **New draft from this one** on a rejected draft | Same, plus **Review** |
| Review screen | — | Diff with the base (`VersionChanges`), bump "1.1.0 → 1.2.0", **Approve and publish**, **Reject** with a reason |
| Rebase dialog | **Update from another version** on an open draft with a base, and on `409 DRAFT_STALE` | Same, also on a submitted draft |
| Threat Arsenal list | "Has a draft" on the card | "Waiting for review" facet and counter; a list of drafts of new payloads, which have no card |
| Delete payload dialog | "This payload has 3 drafts (1 in review). They will be deleted with it." | Same |
| History tab | Draft events, filter versions / drafts / all | Same |
| Notifications | Labels, colours and links of the `DRAFT_*` events | Same |

- `ThreatArsenalActionForm` gets a `submitActions` slot instead of its hard-coded buttons; its zod schema stays,
  since a draft is always complete.
- The customized-copy update dialog is refactored into a `PayloadUpdateTarget`, after `ScenarioUpdateTarget`, with two
  instances: update a customized copy, rebase a draft. It gains the **Edit** choice from `ScenarioConflicts`.
- Gating with the CASL ability on the new `APPROVE` action and the `PAYLOAD_APPROVAL` flag; the server stays the
  authority. Types come from `yarn generate-types-from-api`.
- The draft status chip is its own component. `PayloadStatusComponent` and `threatArsenalStatusUtils` switch over
  the closed `payload_status` union and render an unknown value as `-` with no error; a draft status must never go
  through them.
- No version picker changes: the version select of the inject form and the Versions tab never list a draft (§5
  above).

### 11.8 Out of scope and open questions (as option E left them)

**Out of scope**: the approval on the factory side (reviewed pull requests, `release_approver`, §1); a tenant
setting requiring a second approver (decision 1); test runs of a draft (decision 6); gating the legacy
`/api/payloads` routes (decision 5).

**The questions raised in §1**, with the answer option E gave (superseded by §9 above, which answers them for the
chosen design):

| # | Question | Option E's answer |
|---|---|---|
| 1 | Does a tenant still approve **catalogue versions**, or trust the Filigran release? | Trusted: a catalogue install publishes with no draft. A tenant controls them by customizing, which goes through a draft |
| 2 | Should the platform **store the factory approvals**? | Not needed by this design |
| 3 | What happens to an approval when a **local version is saved in place**? | No approval sits on a version. A save in place is itself a publish: it needs `APPROVE`, or comes from a draft |
| 4 | Which rule applies to **collector payloads**? | Trusted service account, no draft (§5 above) |
| 5 | Does the approval of a **customized copy** depend on its Filigran base? | Publishing a `CUSTOMIZE` draft follows `customize`: refused while the base is revoked (decision 9) |
| 6 | "Not approved" as a refusal reason in `PayloadRevocationService.refusal`, or its own service? | Neither: nothing unapproved exists to refuse at run time |
| 7 | Is **`payload_status`** reused for approval? | No: the draft carries its own status, `payload_status` is unchanged |
| 8 | Which parts of the **prototype** are kept? | See [prototype-review.md](./prototype-review.md) §5 |

Questions this design would have raised about naming a draft's base and showing an in-review version in the
Versions tab are answered for option A in §3 and §5 above (`payload_based_on`; nothing waits as a version — an
open draft is itself the version row, status-filtered out of every picker).
