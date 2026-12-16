# Payload Approval: Technical Design

**Status**: draft. §1 describes what is already on `main`. §2 onward is a first pass at the approval design
itself, reusing §1's model with no new entity for drafts or versions; it has not been reviewed by the team and
every row of §7's open-questions table should be read before relying on it.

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
collector payloads, and possibly catalogue versions despite their factory review (an open question, §1.12).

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

- Every install, uninstall, revoke, lift, update, rollback and save writes a `content_changes` row
  (`ContentChangePublisher` → `ContentChangeListener`), shown in the History tab with the diff of the version
  (`ContentHistoryService`, `POST …/threat-arsenal/{actionId}/history/search`).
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

## 2. Goal

A tenant decides which **locally-authored** payload content is trusted to run: a payload created or edited by
a user who does not hold the new approval capability waits for someone who does. This covers local payloads
and customized copies alike (both are `MANUAL`-source identities, §1.7) — a customized copy gets its own
approval lifecycle, independent of whether its Filigran base is later revoked or updated, the same posture
`PayloadRevocationService` already takes (§1.7, open question 5, now resolved this way).

**Deliberately reuses §1's model as-is**: no new entity for a draft or a version. A draft is a `Payload` row
like any other, under its identity, distinguished only by its status. This is the one question this whole
document exists to answer, and §3 works through what that costs against §1's existing invariants (ADR-020
immutability, the guards of §1.3, the numbering lock of §1.4) rather than assuming it is free.

**Catalogue and collector payloads are explicitly not this document's main subject.** A catalogue version is
never user-edited (§1.3, `PayloadChangeGuard`), so nothing here touches how it is approved, or whether the
factory's own review (§1.1, `release_approver`) is enough — that is open question 1, unresolved. Collector
payloads stay one row, updated in place (§1.7); they still carry the new status values, but never a draft row
(see §4.5 for what that means concretely, and §7 for why the rule itself is still unsettled even inside the
prototype).

## 3. Data model

No new table. Four new values on the existing `Payload.PAYLOAD_STATUS` (§1.2), alongside the unchanged
catalogue ones:

```mermaid
stateDiagram-v2
  [*] --> DRAFT: created or edited by anyone
  DRAFT --> PENDING_APPROVAL: publish, by a non-approver
  DRAFT --> APPROVED: publish, by an approver
  PENDING_APPROVAL --> APPROVED: approve
  PENDING_APPROVAL --> NOT_APPROVED: reject
  APPROVED --> [*]: terminal: editing it opens a new DRAFT
  NOT_APPROVED --> [*]: terminal: fixing it opens a new DRAFT
```

`UNVERIFIED` / `VERIFIED` / `DEPRECATED` keep meaning exactly what they mean today (content trust set by the
system, for catalogue content) and are untouched; the two sets never apply to the same row, since a managed
identity's rows never go through `PayloadLocalVersioning`'s local branch (§1.7).

### 3.1 New columns

| Column | On | Holds |
|---|---|---|
| `payload_approved_by` | `payloads` | Who approved or rejected this row. At most one decision per row, ever (§3.3) |
| `payload_approved_at` | `payloads` | When |
| `payload_rejection_reason` | `payloads` | Set only on `NOT_APPROVED` |
| `payload_identities.latest_approved_payload_id` | `payload_identities` | The highest-numbered `APPROVED` row of the identity — a **second**, separate pointer from the existing `latest_version` (§1.2), which keeps meaning "the one shown/installed" regardless of approval. The prototype already validated this exact shape (`latest_approved_payload_id`, §8 of the open questions) |

Flat columns, not a one-to-many approvals table: because versions are immutable and rejection is terminal
(§3.3, resolving open question 3), a row is decided **at most once**. The prototype's `payload_approvals`
history table exists because *its* unit of approval was a mutable row that could cycle through
pending/approved/rejected repeatedly — a case this design does not have. The existing version list
(`PayloadVersionService.versions()`, §1.11) already enumerates every row of an identity newest first, so it
doubles as the approval history for free, once each row also carries the three columns above.

### 3.2 `payloads` unique constraint becomes partial

`payloads` is unique on `(payload_identity, payload_version)` (§1.2), and the column is `NOT NULL`. A `DRAFT`
row needs some value there, and several can exist at once under one identity (§3.4) — so it inherits its base
version's string cosmetically, which would collide with the real row and with sibling drafts under today's
constraint. Migration: replace it with a partial unique index,
`UNIQUE (payload_identity, payload_version) WHERE payload_status != 'DRAFT'`. The real number is only ever
assigned at publish (§3.3), under the same per-identity lock `PayloadLocalVersioning.addVersion` already
takes (§1.4) — so the existing "two saves at once do not take the same number" guarantee is unaffected.

### 3.3 Lifecycle

- **Create or duplicate**: a new `MANUAL` payload (from scratch, or a customized copy, §1.7) starts `DRAFT`.
  This changes today's behaviour of starting at `UNVERIFIED` (still usable) — deliberately: nothing is usable
  before it clears review.
- **Editing a `DRAFT`**: in place, freely, any number of times — the existing `updateInPlace` path (§1.3), no
  change needed there.
- **Editing anything else** (`PENDING_APPROVAL` / `APPROVED` / `NOT_APPROVED`): always opens a **new** `DRAFT`
  row instead, never in place. This is the one behaviour change `PayloadChangeGuard` needs: today it only
  refuses in-place writes to a **catalogue-managed** row (`CatalogPayloadReadOnlyException`, §1.3); it must
  now also refuse one to a non-`DRAFT` `MANUAL` row, so no code path can mutate an `APPROVED` row directly and
  bypass approval. `PayloadChangeKind`'s PATCH/MINOR/MAJOR classification (§1.4) is no longer consulted to
  decide *whether* to version a `MANUAL` edit — only *how much* to bump the number, and only at publish.
  Several users can hold their own concurrent draft off the same version; whichever publishes first simply
  becomes the next version, no locking, no merge (confirmed acceptable: §3.4).
- **Publish** (new action, on a `DRAFT`): numbers the row after the identity's newest **non-draft** row
  (`SemanticVersion.highest`, scoped to exclude `DRAFT`, §3.5), sets it `APPROVED` if the publisher holds the
  new capability (§5), else `PENDING_APPROVAL`. Resolves open question 3: a save never silently keeps or drops
  an approval, because a save on anything but a `DRAFT` cannot happen at all.
- **Approve** / **Reject** (new actions, on a `PENDING_APPROVAL` row, capability-gated): approve sets
  `APPROVED`, stamps `approved_by`/`approved_at`, advances `identity.latest_approved_payload_id`. Reject sets
  `NOT_APPROVED` with a mandatory `rejection_reason`; nothing about the identity's pointers changes.
- **`NOT_APPROVED` is terminal**, resolved deliberately: no in-place resubmission. Fixing it means drafting
  again (from the latest `APPROVED` row, not from the rejected one, since that keeps a row's one decision
  final) and publishing anew. This is a departure from the prototype, which let a draft `payload_draft_rework`
  a specific rejected row directly (§8 below) — flagged, not re-opened, in §7.
- **Discard a draft**: new action, a real delete of the row. `PayloadDeleteGuard` already permits deleting an
  unused local row (§1.3) and a `DRAFT` is unused by construction (§4), so no guard change is needed — only a
  first-class endpoint, since today's only delete route is the deprecated legacy one with no UI.

### 3.4 Several concurrent drafts, no coordination

A draft is just another `Payload` row sharing the identity, so "several drafts off the same version" is simply
several rows with `status = DRAFT` — no cardinality problem, no coordinating field. Grants already target the
identity (§1.9), so every draft inherits the same visibility as the rest of the version line for free.

### 3.5 What else has to learn about `DRAFT`

A short, closed list — `Payload` rows are only ever read through these services (backend.instructions.md
layering), so this is exhaustive, not "a reviewer reads for it":

| Mechanism | Today | Change |
|---|---|---|
| `PayloadLatestVersionListener` (`@PreRemove`, §1.3) | Recomputes `latest_version` as the highest remaining row | Exclude `DRAFT` (and, for `latest_approved_payload_id`, anything but `APPROVED`) from the candidates |
| `PayloadLocalVersioning.addVersion` numbering (§1.4) | `SemanticVersion.highest` over every version of the identity | Exclude `DRAFT` rows from "the newest version" the next number is computed from |
| `PayloadChangeGuard` (§1.3, §3.3) | Refuses a write to a managed row | Also refuses a write to a non-`DRAFT` `MANUAL` row |
| `PayloadDeleteGuard` (§1.3) | Refuses deleting a managed or in-use row | No change: already permits deleting an unused local row |
| `InjectorContractSpecification.withLatestInstalledPayload` (§4.1) | One row per identity: the one matching `latest_version`, or the sole local version | Add: for a `MANUAL` identity, only a row whose status is `APPROVED` (or the legacy `UNVERIFIED`/`VERIFIED` of a payload predating this feature, §7) is offered at all |
| `PayloadVersionService.versions()` / `refuseUnlessOtherVersion` (§4.2) | Lists every row; refuses only `VERSION_REVOKED` | Exclude `DRAFT`/`PENDING_APPROVAL`/`NOT_APPROVED` from what is offered; refuse switching to one server-side too (new `VERSION_NOT_APPROVED`) |
| `ContentChange` / `ContentHistoryService` (§4.3) | Logs `SAVE`/`UPDATE`/install lifecycle events, keyed by `(contentId, version)` | New `DRAFT_SAVE`, `APPROVE`, `REJECT` actions; new nullable FK so an entry can name the exact row, since several drafts can share a cosmetic version string (§4.3) |

## 4. Enforcement

### 4.1 What is offered when creating an inject

`InjectorContractApi.injectorContracts` (the main search) is filtered by
`InjectorContractSpecification.withLatestInstalledPayload` (§1.5), which already resolves "the one row shown"
purely through `PayloadIdentity`'s pointers — no new query shape, just a new condition reading
`payload_approval` status for `MANUAL` identities, and reading `latest_approved_payload_id` instead of
`latest_version` for that branch.

### 4.2 What is offered when picking a different version

The inject form's version-select (§1.6, feature #9499) and the Versions tab both read
`PayloadVersionService.versions()` — this **is** "the picker," not a read-only history view. It must exclude
`DRAFT`, `PENDING_APPROVAL` and `NOT_APPROVED` for a `MANUAL` identity: you cannot create an assessment, or
move one to, a version that is not `APPROVED`. `refuseUnlessOtherVersion` (used by `otherVersionAction` /
`otherVersionActionById`, which back `PayloadUsageMoveService` and `ScenarioInjectService`, §1.6) gets the
same rule server-side, alongside its existing `VERSION_REVOKED` refusal — a picker filter alone does not stop
a crafted request from targeting a pending or rejected version directly.

**Not the same surface as the payload's History tab** (§4.3): a `PENDING_APPROVAL` or `NOT_APPROVED` row is
invisible to the picker, but still shows there, so a reviewer or the author can see review in progress, or why
something was rejected.

### 4.3 History: every draft save, not just publishes

Today, an in-place edit never writes a `ContentChange` row — only `PayloadLocalVersioning.addVersion` does
(§1.10), because only version-creating saves were worth logging. Since a `DRAFT` is always edited in place
(§3.3), logging it needs the mechanism to learn two new things, not just a new call site:

- A new `Action.DRAFT_SAVE`, with `madeVersion() = false` — logged, shown, but never fed into
  `changesFromPrevious`'s diff-by-version-string path (§1.11), which assumes a version string identifies one
  row.
- A new nullable FK, `content_change_payload_id` — because several concurrent drafts can share the same
  cosmetic version string (§3.2), `(contentId, version)` alone can no longer tell them apart.
- Two more actions, `APPROVE` and `REJECT`, published from the new approval service, so a decision shows in
  the same History tab as every other lifecycle event.

The draft's own in-place-edit path calls `changePublisher.changed(draft, Action.DRAFT_SAVE, Mode.MANUAL)` on
every save, mirroring exactly what `addVersion` already does for version-creating ones.

### 4.4 Mirroring revocation's enforcement depth

§1.8 lists revocation's three enforcement points: the launch check (`HealthCheckUtils`), the executor
(`Executor.executePhase1`), and the implant fetch (`ExecutableInjectService`). Resolving open question 6: "not
approved" gets the same three, in a new `PayloadApprovalService` read at those points (not folded into
`PayloadRevocationService.refusal`, since approval and revocation are separate lifecycles with separate
capabilities). In the normal flow, no inject should ever be attached to a non-`APPROVED` version (§4.1, §4.2
already prevent it) — this is defence in depth, the same spirit as §1.3's "safety nets" for paths that bypass
the picker.

### 4.5 Collector payloads

Not versioned (§1.7): one row, updated in place, found by external id. They still carry a
`payload_approval`-relevant status, but never go through `PayloadLocalVersioning`'s draft/publish branch — an
update just re-decides the one row's status by the same create/edit rule as anything else. **What that
decision actually is remains open** (§7): the prototype itself reversed it mid-flight (see §7, question 4).

## 5. API and RBAC

- New capability `APPROVE_THREAT_ARSENALS` → `pair(ResourceType.THREAT_ARSENAL, Action.APPROVE)`, a new
  `Action.APPROVE` value, sibling of `ACCESS_THREAT_ARSENALS` (§1.9). This follows the capability shape
  **already used for every other payload-adjacent right on `main`** (`ACCESS_THREAT_ARSENALS`,
  `MANAGE_THREAT_ARSENALS`, `REVOKE_THREAT_ARSENALS`, §1.9) rather than a bespoke `PAYLOAD`-scoped capability —
  and matches what the prototype independently converged on (`APPROVE_THREAT_ARSENALS`, §8).
- New routes, `io.openaev.api.payload` (new package — never `rest/`, backend.instructions.md):
  `POST {TENANT_PREFIX}/payloads/{id}/publish`, `/approve`, `/reject`, `/discard`, each `@AccessControl`-gated
  on the new capability (approve/reject/discard) or plain write rights (publish). Approve/reject follow the
  `THREAT_ARSENAL` grant model already in place (resource = identity, §1.9): a grant covers every version,
  including drafts.

## 6. Frontend

- `threatArsenalStatusUtils.ts` and `PayloadStatusComponent.tsx` currently have closed status
  unions/switches with silent fallbacks (an unrecognised value renders as "Deprecated" styling or `-`) — both
  need the four new values in the same PR that adds them, not after.
- New draft affordances: create, edit in place, publish, discard — none of which the UI offers today even for
  the legacy delete route (§3.3).
- Approve/reject UI on a `PENDING_APPROVAL` row, capability-gated, with a mandatory reason on reject.
- The inject-creation picker and the Versions tab's "move to this version" picker both exclude
  `DRAFT`/`PENDING_APPROVAL`/`NOT_APPROVED` (§4.2); the History tab shows every `ContentChange`, including the
  new `DRAFT_SAVE`/`APPROVE`/`REJECT` ones, unfiltered (§4.3).

## 7. Out of scope and open questions

**Out of scope**: the approval on the factory side (reviewed pull requests, `release_approver`, §1). This
document designs the tenant side only.

**Open questions** raised in §1, with where this draft leaves each one:

| # | Question | Status | Notes |
|---|---|---|---|
| 1 | Does a tenant still approve **catalogue versions**, or trust the Filigran release? | **Open** | Not addressed: §2 scopes this document to `MANUAL` content only |
| 2 | Should the platform **store the factory approvals** (`release_approver`, per-entry approvers)? | **Open** | Depends on question 1 |
| 3 | What happens to an approval when a **local version is saved in place**? | **Resolved** | It cannot happen: editing anything but a `DRAFT` always opens a new draft instead (§3.3) |
| 4 | Which rule applies to **collector payloads**? | **Open** | The prototype itself reversed its own decision mid-flight: "stay Pending" (BRIEF.md, 2026-10-07/08) vs. a later commit, "collectors write as the integrations service account and are auto-approved" (`4cec3d96d3`, §8). Neither is adopted here |
| 5 | Does the approval of a **customized copy** depend on its Filigran base? | **Resolved** | No: independent lifecycle, own identity, same posture as revocation (§2) |
| 6 | Is "not approved" **one more refusal reason** in `PayloadRevocationService.refusal`, or its own service read at the same enforcement points? | **Resolved** | Own `PayloadApprovalService`, same three enforcement points as revocation (§4.4) |
| 7 | Is **`payload_status`** (`UNVERIFIED` / `VERIFIED` / `DEPRECATED`) reused for approval? | **Resolved** | Yes: four new values added alongside, never mixed with the catalogue ones (§3) |
| 8 | Which parts of the **prototype** (`feature/approval-prototype`) are kept? | **Partially resolved** | Not the schema: its `payload_versions`/`payload_drafts` tables and ADR-018 "variants" machinery predate and conflict with the content-hash/semver model actually on `main` (§1). Kept: the `APPROVE_THREAT_ARSENALS` capability shape (§5), the three-point enforcement list (§4.4), a `payload_approvals`-style audit trail was considered and deliberately **not** kept — flat columns are enough once a row is decided at most once (§3.1) |
| 9 | Does a draft need an explicit "based on" / "reworks this rejected version" pointer? | **New, open** | This draft resolves it as "no — implicit via identity + status" (§3.3), unlike the prototype's explicit `payload_draft_source`/`payload_draft_rework` columns. Revisit if the UI needs to show that lineage explicitly rather than inferring it |
| 10 | Should the Versions tab show a pending/rejected version as a disabled entry, or omit it entirely? | **New, open** | §4.2 omits it from the picker outright; whether the tab additionally surfaces "a version is awaiting review" as a banner (as opposed to only via the History tab) is a product call, not decided here |
| 11 | Partial unique index and `ContentChange` schema changes | **New, needs review** | §3.2's constraint change and §4.3's new `ContentChange` column are both migrations on existing tables; neither has gone through `review-migration` yet |
