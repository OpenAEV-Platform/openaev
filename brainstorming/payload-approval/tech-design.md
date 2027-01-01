# Payload Approval: Technical Design

**Status**: draft. Read in order:

1. **§1** describes what is already on `main`: payload versioning, which the approval builds on.
2. **§2** is the brainstorming: the need, the options studied for storing a draft (A to E), the prototype, and the
   chosen one, **option A**: a draft is a `payloads` row with an approval status. The decision is recorded in
   [ADR-028](../../adr/ADR-028-payload-drafts-are-payload-rows-with-an-approval-status.md).
3. **§3** is the technical design of option A; §3.7 lists what is out of scope and the questions still open.

The phased build is in [implementation-plan.md](./implementation-plan.md).

**Builds on**: the Scenario Factory work (epic #5912, issue #8969): the platform side by Romuald Lemesle in
this repository, and the Python side (`scenarios` repository and its collector) by Laurent Giovannoni (§1.1).
The platform work started as one draft PR,
[#8731](https://github.com/OpenAEV-Platform/openaev/pull/8731) *immutable versions of payloads and
scenarios* (closed, not merged), and reached `main` as about fifteen smaller PRs (listed in §1.1).

**Decisions already taken**: [ADR-019](../../adr/ADR-019-catalogue-distribution-the-platform-verifies-the-collector-transports.md)
(catalogue distribution), [ADR-020](../../adr/ADR-020-immutable-payload-versions-under-a-shared-identity.md)
(immutable versions under a shared identity), [ADR-021](../../adr/ADR-021-payloads-recognised-by-a-hash-of-their-content.md)
(content hash). All three are still *Proposed*. This design adds
[ADR-028](../../adr/ADR-028-payload-drafts-are-payload-rows-with-an-approval-status.md) (drafts as payload rows),
*Proposed*.

**Prototype**: an approval prototype exists on `feature/approval-prototype` (Soumaya Boussaha, POC
[#8366](https://github.com/OpenAEV-Platform/openaev/pull/8366), PRs #8417, #8888, #8906, #9470, #9761, #9821
and others). It is **not on `main`**: 37 commits ahead, and none of its code (approval status, `APPROVE`
capability, drafts) exists on `main`. §1 describes `main` only; §2.3 says what the design keeps from the prototype.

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
collector payloads, and possibly catalogue versions despite their factory review (§3.7, question 1).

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
by hand. **This design removes it** (D12, §3.2): no three-way merge, for a copy as for a draft. What it does on `main`:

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

Points the approval design has to take into account, settled in §2 and §3:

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

## 2. Brainstorming: spikes and chosen solution

### 2.1 The need

**Maker-checker on Threat Arsenal content.** 

> 👀 **Maker-checker** (also called the "four-eyes principle") is a control where one person does the work and a different person checks it before it takes effect. It comes from banking: one clerk enters a payment (the maker), and a second one reviews and releases it (the checker). No single person can push a change through alone.

Here, an **author** (user A) creates payloads and drafts new versions but
cannot make anything runnable. An **approver** (user B, *Approve content* right) publishes: A's drafts after review,
drafts that only approvers edited, or a version saved directly with no draft at all.

| Persona | Rights | Can do | Cannot do |
|---|---|---|---|
| **Author** (user A) | *Manage* Threat Arsenal | Create a payload, draft a new version of an existing one, edit their draft, send it for review | Make a draft runnable, approve a draft |
| **Approver** (user B) | *Approve content* on top of *Manage*; a role with *Approve content* alone only reviews | Everything A does, plus: save a version directly with no draft; publish with no review a draft that only approvers edited (D13); approve or reject a draft A edited, with a reason | — |

What the design must guarantee:

1. **Content that is not approved never runs**: not in an inject, an atomic testing, an implant fetch, an export or
   a scenario import on another platform, and not in a test run before review (D4).
2. **The approval is recorded**: every user who edited the draft, who approved, when, and on which content.
3. **Nothing changes for a tenant that does not want maker-checker**: every role that writes today keeps publishing
   directly.

### 2.2 Options studied

A spike on this branch weighed **where a draft lives** between its first save and its approval. Six options:

| Option | A draft is… | Verdict |
|---|---|---|
| **A** | a `payloads` row with an approval status; every reader that offers a version to run skips the rows not approved | **Chosen** (§2.4, ADR-028) |
| B | a row of a separate `payload_drafts` table, its content stored as JSON (the prototype's drafts) | Dropped: every later change to the payload model needs a migration that rewrites JSON documents in Java, with no database constraint to catch a mistake |
| C | nothing: no draft, an approval status on each version | Dropped: every edit is a numbered version at once, with no place to work before review |
| D | the prototype's hybrid: JSON drafts, then a pending version waiting for approval | Dropped: B's cost for drafts, and the prototype's own versioning model (§2.3) |
| E | a row of its own typed tables that mirror `payloads` (`payload_drafts`, child and link tables), with no version number and no contract | Studied in full, not chosen (below) |
| E′ | a `payloads` row with no version and no contract | Dropped: A's filtering cost, and breaks `NOT NULL` on `payload_version` |

**A against E**, the two options studied in full. Option A was worked out by Johanah Lekeu on branch
`approval-path-same-table` (`098214cb23`); option E was designed on this branch, and its draft model built in draft
PR #10645.

| | Option A | Option E |
|---|---|---|
| Schema | `payloads` gains four status values, approval columns and `payload_based_on`; its unique index becomes partial; `payload_identities` gains `latest_approved_payload_id` | About nine new tables (draft, child and link tables); `payloads` untouched |
| Java model | Unchanged classes; `payload_status` carries two meanings (catalogue trust and approval) | `PayloadDraft`, 6 subclasses and 4 child entities: an independent copy of `Payload` |
| What stops unapproved content from running | The readers that offer a version to run skip rows not `APPROVED` (§3.3), and a run-time check at launch, executor and implant fetch | A draft is not a payload: no row, no contract, nothing can run it |
| Failure mode | **Fails open**: a reader that forgets the filter offers or runs unapproved content | **Fails closed**: a field missing from the mirror fails a reflection test in CI |
| Upkeep | Each new reader of `payloads` must remember to skip drafts | Each change to a content column of `payloads` is made twice, in one migration |
| Publish | Numbers the draft row under the identity lock | Maps the draft to the save input and runs `main`'s save path as the approver, through a mapper and a transient `Payload` |
| Migration risk | On a large, busy table: the unique index is rebuilt, and pods of the previous release may read the new status values during a rolling deploy | New tables only |

**Why A**: E was first preferred because a draft could not become reachable by accident, and because A's drafts
seemed to take a version number at every save. A partial unique index,
`UNIQUE (payload_identity, payload_version) WHERE payload_status != 'DRAFT'`, removes the second point: numbering
waits until publish, exactly as in E. What is left of A's cost is a list of readers to teach about `DRAFT` (§3.3),
closed and enumerable since `Payload` rows are read through a small set of services. Against it, A keeps one model
to evolve: typed columns, files, the content hash, the diff engine, the history mechanism and one validation path,
all of which E would duplicate. The link from a draft to the version it was created from is a self-referential FK
on the same table, instead of a cross-model FK from a mirror entity into `payloads`.

**Shared by both options**, and kept for A:

- the **out-of-date warning**: a draft whose base is no longer the newest version can still be published, after a
  warning, with no rebase (D12, §3.2);
- the **notifications** of draft events as semantic events on the existing `PAYLOAD` trigger, and the fix of its
  recipient check on `main` (§3.5);
- the **capability** `APPROVE_THREAT_ARSENALS` (§3.4).

### 2.3 The prototype

The prototype (`feature/approval-prototype`, draft PR #8366) is option D: drafts stored as JSON of the action form,
then publishing makes a numbered version that waits for approval (`PENDING`, `APPROVED`, `REJECTED`, `SUPERSEDED`).

It branched from `main` on 2026-10-07, before payload versioning landed, and carries **its own, earlier versioning
model**: its own identity migration and column names, `PayloadVersionService.addVersion` instead of
`PayloadLocalVersioning`, versioning of collector payloads, a `content_history` table instead of `content_changes`,
and Jackson 2. Every approval migration references the branch's columns, so reuse means **re-implementing on
`main`'s model**, not rebasing.

| Prototype element | Verdict for option A |
|---|---|
| `APPROVE_THREAT_ARSENALS`, child of `ACCESS_`, backfilled on roles holding `MANAGE_` or `DELETE_` (opt-in maker-checker) | **Kept** (§3.4) |
| `payload_identities.latest_approved_payload_id` | **Kept** (§3.1) |
| `PayloadApprovalGate`, only `APPROVED` runs | **Kept** at the three points revocation already checks, as `PayloadApprovalService` (§3.3) |
| "What this change does" on unsaved content | **Kept**: `PayloadChangeKind.of` on an in-memory candidate |
| `VersionApprovalPanel` (diff, Approve / Reject) | **Reused** as the review screen, diffing against `payload_based_on` |
| `ThreatArsenalDraftEditor` (Save draft / Publish / Discard) | **Reused** for the actions of the action form (§3.6) |
| Drafts as JSON of the form, validated only at publish | **Dropped** (option B) |
| `SUPERSEDED` status | **Dropped**: a draft whose base has moved is flagged out of date, and publishing it warns first (D12, §3.2) |
| Rework rewriting a rejected row in place | **Dropped**: a redraft is a new row, the rejected one stays as it is (D8, D9) |
| Drafts editable by anyone with `WRITE` | **Changed**: every reader sees drafts, only their author and the approvers edit them (D2) |
| Live triggers `APPROVAL_PENDING` / `REJECTED` | **Changed** to `DRAFT_*` events on the `PAYLOAD` trigger (§3.5) |

### 2.4 Chosen solution: option A

Decision: [ADR-028](../../adr/ADR-028-payload-drafts-are-payload-rows-with-an-approval-status.md).

A draft is an ordinary `payloads` row carrying an approval status. Like every payload row on `main`, it gets its own
injector contract **when it is first saved**, kept in sync at each save: the Threat Arsenal routes address a draft
by that contract (`actionId`, §3.4), and the readers that offer a contract to run skip it while it is not `APPROVED`
(§3.3). **Publish** numbers the row under the identity's existing lock and keeps its contract, reusing `main`'s own
save path. No second table, no mirrored model, no sync test to keep two schemas in step.

| Principle | Consequence |
|---|---|
| **A draft is a `payloads` row** | Every mechanism that already reads `payloads` — numbering, the content hash, files, the contract, history — works on a draft unchanged. The price: every mechanism that **offers a version to run** must learn to skip one that is not `APPROVED` (§3.3) |
| **Numbering is deferred to publish** | A partial unique index, `UNIQUE (payload_identity, payload_version) WHERE payload_status != 'DRAFT'`, lets several concurrent drafts share a cosmetic, non-unique version string; the real number is given at publish, under the same lock `PayloadLocalVersioning.addVersion` already takes (§3.1, §3.2) |
| **A draft keeps an explicit, active link to the version it was created from** | `payload_based_on`, a self-referential FK (§3.1), answers "what is this a draft of" for display and "has the base moved since" for the out-of-date warning |
| **Every published version is approved** | Publish and approve are two different actions (§3.2): publish only assigns the number and opens the review; nothing a draft produces can run before `APPROVED` |
| **Review depends on who edited, not on who publishes** | Every editor of a draft is recorded; publish skips the review only when every one of them holds *Approve content* (D13, §3.2) |
| **Nothing changes by default** | The migration gives *Approve content* to every role that writes today; maker-checker starts when an admin removes it from the authors' roles |

### 2.5 Decisions

Taken during the spike for every storage option, and kept for option A. The design refers to them as *Dn*.

| # | Question | Decision |
|---|---|---|
| D1 | May an approver publish **their own** draft, or save with no draft? | **Yes, both**, as long as no user without `APPROVE` edited the draft (D13). Publishing it is recorded as a self-approval; a direct save is the save path of `main`, recorded by its `SAVE` row. A later tenant setting could require a second approver |
| D2 | Who sees others' drafts? | **Everyone** who can read the payload, whoever wrote them. Editing stays with the author and the approvers. A draft never runs, so showing it exposes nothing that runs, and authors see each other's work before starting a duplicate fix |
| D3 | Do the deprecated `/api/payloads` routes (client-python) require `APPROVE`? | **No, kept as they are for now**: a known bypass of the review, listed as a named exception in the architecture test (§3.3). Revisit when the routes are removed |
| D4 | Can an author **test-run** a draft on an agent before review? | **No**, in any form: no test run, no ephemeral or unlisted version. An author who needs to try it asks an approver to publish it |
| D5 | Import: draft or direct publish? | **It depends on the user's rights.** With `APPROVE` the import publishes, as today. Without it, a Threat Arsenal import makes an `IMPORT` draft; a scenario import is refused instead (D11). Payloads matched to an installed version are reused and need no draft |
| D6 | Does a draft of a customized copy need its Filigran base not to be revoked? | **Same rule as `customize` today**: refused while the base is revoked, with the same error; the draft can be published once the revocation is lifted |
| D7 | What happens to open drafts when the payload is deleted? | **Deleted with it, after a confirmation**: the delete dialog counts them first. Their `content_changes` rows stay (D10) |
| D8 | Can several new drafts start from the **same rejected one**? | **Yes**, with no limit and no lock. Each one can be published; once one is, the others are out of date and warn before publishing (D12) |
| D9 | Does a new draft from a rejected one keep the **rejected one's base**? | **Yes**, since its content was written against that version. If a newer version appeared meanwhile, it is out of date and publishing it warns first (D12). It carries the rejected one's editors, so it goes to review again (D13) |
| D10 | Keep the history rows of a discarded draft? | **Keep them**: `content_changes` rows are never deleted, their link to the draft set to null |
| D11 | Scenario import without `APPROVE`, with payloads that match no installed version? | **Refused as a whole**: an inject cannot point to a draft. Nothing is written, and the error lists the payloads to publish first; re-importing then reuses them through `PayloadVersionMatcher` |
| D12 | How does a draft catch up with a version published after its base? | **It does not.** No rebase and no three-way merge. An out-of-date draft can still be published: the user sees a warning that a newer version exists and that publishing replaces its content, and confirms. To keep the newer content, the author starts a new draft from the newest version and redoes the change instead. The three-way merge that `main` uses to update a customized copy's base (`PayloadCustomizationService.update`, §1.7) is **removed** too: to follow a newer Filigran version, a user customizes it again. Decided with product |
| D13 | When does a published draft need a review? | **When any of its editors lacks `APPROVE`.** Every user who saves the draft is recorded as one of its editors. Publish goes straight to `APPROVED` only if every editor held `APPROVE` when they saved; if even one did not, it goes to `PENDING_APPROVAL`, whoever publishes. A redraft inherits the editors of the rejected row, since it carries their content. Decided with product |

---

## 3. Tech Design

### 3.1 Data model

```mermaid
stateDiagram-v2
  [*] --> DRAFT : create, duplicate, edit (new version), redraft from a rejected one
  DRAFT --> DRAFT : edit, rename (records the editor)
  DRAFT --> PENDING_APPROVAL : publish, an editor lacks APPROVE (D13) — numbers the row, keeps its contract
  PENDING_APPROVAL --> APPROVED : approve
  PENDING_APPROVAL --> NOT_APPROVED : reject, with a reason
  DRAFT --> APPROVED : publish, every editor holds APPROVE, or direct save (approver) — self-approval
  NOT_APPROVED --> DRAFT : new draft from it, a new row, same base (D9)
  DRAFT --> [*] : discard
  NOT_APPROVED --> [*]
  APPROVED --> [*]
```

**On `payloads`**:

| Column | Holds | Existing? |
|---|---|---|
| `payload_status` | Four new values beside the catalogue ones (`UNVERIFIED`, `VERIFIED`, `DEPRECATED`): `DRAFT`, `PENDING_APPROVAL`, `APPROVED`, `NOT_APPROVED` | ✏️ Changed — the column now carries two unrelated meanings (catalogue trust and approval lifecycle); `PayloadStatusComponent` and `threatArsenalStatusUtils` must learn the new values instead of rendering `-`. Existing values are kept, never rewritten (below) |
| `payload_approved_by`, `payload_approved_at` | Who approved, when | 🆕 |
| `payload_rejection_reason` | Mandatory on reject | 🆕 |
| `payload_needs_review` | `true` once any save of the draft is made by a user without `APPROVE`; never reset while `DRAFT`; copied by a redraft. Read at publish (D13). Only with option 1 of A7 | 🆕 |
| `payload_based_on` | Self-referential FK, `ON DELETE SET NULL`: the exact version this draft or redraft was created from | 🆕 |
| `payload_version` | Unchanged type, but a `DRAFT` row carries a **cosmetic**, non-unique string (its base's number, or a placeholder for a brand-new payload) until publish | ✏️ Changed, see index below |

**Identity of a draft**: every draft has a `payload_identity` from its first save, since the column is `NOT NULL`
(`Payload.identity`, migration `V6_20261110090000000__Payload_identities`); no constraint is relaxed. A draft of a new
payload (create, duplicate, customize, import) gets a **new identity** at that save, as `main`'s create path does;
a draft of a new version keeps the identity it edits. A new identity whose only rows are drafts has no
`latest_version` and no `latest_approved_payload_id`, so no picker shows it (§3.3); discarding its last draft
deletes the identity with it.

**Origin**: not a new column. Only the rules that need it are inferred, from fields that are always set:

| Origin | Inferred from | Used by |
|---|---|---|
| `NEW_VERSION` | `payload_based_on` is a row of the **same** identity | The out-of-date warning (§3.2) |
| `CUSTOMIZE` | `payload_base` (the Filigran version) is set, exactly as `customize` sets it today (§1.7) | The revoked-base refusal (D6) |
| `DUPLICATE` | `payload_based_on` is a row of **another** identity, no `payload_base` | Display only |
| `NEW`, `IMPORT` | No `payload_based_on`, no `payload_base` | Nothing tells them apart, and no rule needs to: both are a first draft of a new identity |

**Approved statuses**: a row is *approved* when its `payload_status` is `APPROVED` **or** one of the catalogue values
`UNVERIFIED`, `VERIFIED`, `DEPRECATED`; only `DRAFT`, `PENDING_APPROVAL` and `NOT_APPROVED` are not. Every
"skips a row that is not `APPROVED`" of §3.3 uses that set. So the migration rewrites no status, and every existing
writer and reader of the catalogue values keeps working unchanged:

| Existing code | Reads or writes | Still works because |
|---|---|---|
| `PayloadService.deprecateNonProcessedPayloadsByCollector` | Writes `DEPRECATED` on collector payloads no longer sent | `DEPRECATED` counts as approved: the payload stays runnable, as today |
| `ThreatArsenalService.isEligibleForDeletion`, `ThreatArsenalActionPopover` (`disableDelete`) | Allow deleting a collector action only when `DEPRECATED` | The value is never overwritten by the migration |
| `PayloadStatusComponent`, `PayloadDeprecatedChip`, `ContractFacets` | Show and filter the catalogue values | Unchanged; they only learn the four new values |
| Duplicate (`PayloadUtils.setStatus`) | Writes `UNVERIFIED` on the copy | Counts as approved when the copier holds `APPROVE`; without it the copy is a `DRAFT` (§3.3) |

A row written by publish or approve gets `APPROVED`; a row written by a trusted path (§3.3) keeps the value it gets
today.

**On `payload_identities`**:

| Column | Holds | Existing? |
|---|---|---|
| `payload_identity_latest_version` | Unchanged: the semver-max of every **non-draft** row (so numbering keeps increasing across a rejection) | ✏️ Computation changed, excludes `DRAFT` rows |
| `payload_identity_latest_approved_payload_id` | The newest **`APPROVED`** version: what pickers and the Threat Arsenal card show. Unlike `latest_version`, which is null for a local payload with one version (`PayloadIdentity.latestVersion`), it is set for every identity with an approved row. It says nothing about installation: an uninstalled catalogue payload keeps it, and readers check `latest_version != null` on a managed identity for that (§3.3) | 🆕 |

**Index**: `UNIQUE (payload_identity, payload_version)` becomes a **partial** index,
`WHERE payload_status != 'DRAFT'`. Several concurrent drafts can carry the same cosmetic version string; the
constraint only bites once a row is published and gets its real number.

**On `content_changes`**: `content_change_payload_id` (FK to `payloads.payload_id`, `ON DELETE SET NULL`), used
for a `DRAFT_SAVE`, `APPROVE` or `REJECT` row, since several drafts can share the `(contentId, version)` string
their rows are otherwise keyed by. A published row's `SAVE` row keeps using `(contentId, version)` as it does
today, once that pair is unique again.

**No new table, no child table, no join table, no mirror model.**

### 3.2 Lifecycle and publish

| Transition | Who | What happens |
|---|---|---|
| Save draft | `MANAGE_` (`CREATE`/`WRITE` on the identity) | Normal save path, `PayloadLocalVersioning`-style: a hashed change still gets its own row (so several named drafts can coexist), but it stays `DRAFT`, keeps a cosmetic version, and its contract is synced as usual. Records the user as an editor (below) |
| Edit, rename | The author or an approver while `DRAFT` (D2) | A further edit of the same open draft updates it in place — unlike `main` today, a `DRAFT` row is mutable until publish (the save path updates a `DRAFT` in place even when its hashed content changes; `PayloadChangeGuard` already allows local rows, §3.3). Records the user as an editor |
| Publish, an editor lacks `APPROVE` | `MANAGE_` or `APPROVE` | Locks the identity, assigns the real number (`PayloadLocalVersioning.addVersion`, excluding `DRAFT` rows from "newest"), writes the `SAVE` history row, status → `PENDING_APPROVAL` (D13) |
| Publish, every editor holds `APPROVE` / direct save | `APPROVE` | Publish and approve happen as one step: status goes straight to `APPROVED`, recorded as a self-approval (`payload_approved_by` = the publisher) (D1, D13) |
| Approve | `APPROVE` | Status → `APPROVED`; `payload_approved_by`/`_at` set; the identity's `latest_approved_payload_id` updated |
| Reject | `APPROVE` | Comment mandatory (`payload_rejection_reason`); status → `NOT_APPROVED`, final |
| New draft from a rejected one | `MANAGE_` or `APPROVE` | A **new** `payloads` row, content deep-copied, `payload_based_on` copied from the rejected row's own base, not the newest version (D9); several redrafts of the same rejected row are allowed (D8) |
| Discard | The author or an approver, while `DRAFT` | Deletes the row (`PayloadDeleteGuard` already permits deleting an unused local row, §3.3); its `content_changes` rows are kept, `content_change_payload_id` set to null (D10) |

**Editors and the review rule** (D13): every save of a draft, its creation included, writes a `DRAFT_SAVE` row in
`content_changes` with the user (`content_change_user`) and `content_change_payload_id` (§3.5). These rows are the
draft's editors, kept as its history: the review screen lists them, and they stay after publish, reject or discard
(D10). A save by a user without `APPROVE` also sets `payload_needs_review`, which publish reads instead of
re-checking every editor's rights:

| Editors of the draft | Publish gives |
|---|---|
| Every one held `APPROVE` when they saved | `APPROVED`, self-approval (D1) |
| At least one did not | `PENDING_APPROVAL`, whoever publishes, approver included |

The flag records the rights **at the time of the save**: a user given `APPROVE` later does not clear a review their
earlier edit made necessary, and one losing it later does not add a review to a draft they edited as an approver.
Whether to use the rights at the time of the save or at publish is open for product (A7, §3.7); this section
describes the proposal, option 1. A direct save by an approver is a draft with one editor holding `APPROVE`, so it
publishes as today.

**Version number**: computed at publish from the diff between the **latest existing version** of the payload and
the draft (`PayloadChangeKind.of(latest, draft)`), never from the diff against `payload_based_on`: the new number is
`kind.next(latest)`, through `PayloadLocalVersioning.addVersion` under the identity lock. When the draft has **no
hashed change** against the latest version (`PayloadChange.kind()` is empty), for example a redraft of the newest
rejected version published unchanged, or a draft that only changed metadata, publish still makes a new version
numbered `PATCH`, as `PayloadCustomizationService.update` already does (`kind().orElse(Hashed.Change.PATCH)`):
publish never updates an existing version in place, unlike `main`'s save path. The review screen still diffs
against `payload_based_on`, which shows what the author changed (§3.6).

**Out-of-date draft** (D12): a `NEW_VERSION` draft whose `payload_based_on` is no longer the identity's newest
`APPROVED` version is **out of date**. Publishing it is allowed, with a warning. Nothing is stored for it: the
draft's `payload_based_on` is compared with its identity's `latest_approved_payload_id`, both already in the model
(§3.1). The draft output carries both versions' numbers, and the UI shows the warning when they differ, on the draft, on the
review screen and in the publish confirmation: *"This draft is based on v1.1.0; v1.2.0 was published since.
Publishing replaces v1.2.0's content with this draft's."* The published row takes the next number above the newest,
as any publish does. On `main` today, publishing from an older version silently loses the newer content (§1.4); this
design makes that loss visible instead of silent. There is **no rebase and no three-way merge**: to keep the newer
content, the author starts a new draft from the newest version and redoes the change, with the old draft's diff
against its base as a guide.

**Removed from `main`** (D12): the update of a customized copy's base (`PayloadCustomizationService.update`,
`PayloadCustomizationMerge`, `MergeStatus`, `MergeChoice`, its endpoint and its dialog, §1.7). A copy keeps its
base; to follow a newer Filigran version, the user customizes that version again and moves the injects
(§1.6).

### 3.3 Enforcement and write paths

**Every** reader of `payloads` that can offer a version to run must learn to skip a row that is not `APPROVED`.
This is option A's central cost (§2.2); the table below is the full list, each one a small, mechanical change to an
existing filter:

| Reader on `main` | What it does today | Change for option A |
|---|---|---|
| `InjectorContractSpecification.withLatestInstalledPayload` | One row per identity, `identity.latestVersion`'s contract | Reads `identity.latestApprovedPayloadId` instead; a managed identity must also have `identity.latestVersion != null`, so an uninstalled catalogue payload stays hidden (`CatalogPayloadService.uninstall` only clears `latestVersion`) |
| `PayloadVersionService.versions()` | Every version row, newest first (inject form's version select, Versions tab) | Excludes `DRAFT` and `PENDING_APPROVAL`; a `NOT_APPROVED` row stays listed (grey, non-selectable), since it is still part of the payload's history |
| `PayloadVersionService.refuseUnlessOtherVersion` | Refuses `VERSION_REVOKED` | Also refuses a new `VERSION_NOT_APPROVED` |
| `PayloadLocalVersioning.addVersion`, numbering | `SemanticVersion.highest` of every version row | Excludes `DRAFT` rows (they carry a cosmetic number, not a real one) |
| `PayloadLatestVersionListener` (`@PreRemove`) | Recomputes `latest_version` as the highest remaining row | Excludes `DRAFT`; also recomputes `latest_approved_payload_id` if the removed row was it |
| `PayloadChangeGuard` (`@PreUpdate`) | Refuses writing a catalogue row (`payload.isManaged()`); a local row, collector payloads included, may be updated in place | **Unchanged.** It runs at flush on every update, so a refusal of non-`DRAFT` local rows would also refuse publish, approve and reject, and the collector upsert, which updates its row in place. A published row's content is protected by the save path instead: a user save with a hashed change on a non-`DRAFT` row makes a new row, as `PayloadUpdateService` already does (`updateInPlace` only when nothing hashed changed), and a `DRAFT` when the user lacks `APPROVE`. Publish, approve and reject only write `@NotHashed` columns (status, approval columns). Tested: each transition passes the guard, and a published row's `payload_content_hash` never changes |
| `PayloadDeleteGuard` (`@PreRemove`) | Refuses deleting a catalogue or in-use row | Unchanged: a `DRAFT` is never in use, so discarding one already works |
| Launch check, executor, implant fetch (`PayloadRevocationService`, §1.8) | Refuse a revoked version | A new `PayloadApprovalService`, read at the same three points, refuses a non-`APPROVED` version the same way a revoked one is refused today |
| Threat Arsenal search (authoring and review) | Shares `withLatestInstalledPayload` with the inject picker's search (`InjectorContractService`): one row per identity | **Split from the runnable search**: a new predicate returns each identity's approved row as above **plus** its `DRAFT`, `PENDING_APPROVAL` and `NOT_APPROVED` rows the user can read (D2), so the "my drafts", "waiting for review" and "rejected" facets (§3.4) find them. Only the Threat Arsenal screens use it; nothing in it can be picked for an inject |
| Inject picker search, catalogue matching, export | List / match contracts | Keep the runnable predicate above (approved row only, installed check on managed identities) |

**Payloads that exist before the feature** keep their status, and count as approved (§3.1, *Approved statuses*):
no version anyone runs today changes behaviour, and no status is rewritten.

**At write time**, every path that creates or changes a version requires `APPROVE`, or produces a `DRAFT`:

| Path | With `APPROVE` | Without `APPROVE` |
|---|---|---|
| Threat Arsenal create / update / duplicate | Publishes straight to `APPROVED`, as today | Saves as `DRAFT` (`MANAGE_` only); the UI offers **Save draft**, never a direct publish |
| Customize a catalogue payload | Publishes, as today | `CUSTOMIZE` draft, refused while its Filigran base is revoked, as `customize` is today (D6) |
| Threat Arsenal import | Publishes, as today | `IMPORT` draft, `payload_status = DRAFT`, returned instead of the action (D5) |
| Scenario import with embedded payloads | Publishes unmatched payloads, as today | Matched payloads reused as today; any unmatched one refuses the **whole** import, listing the payloads to publish first (D11) |
| Legacy `/api/payloads` (client-python) | Unchanged | Unchanged: a known bypass, kept for now (D3) |
| Catalogue install, collector upsert, starter packs, migrations | Unchanged: trusted or system paths, created `APPROVED` | Unchanged |

**Guards, as tests**: an architecture test that every public method writing a `payloads` row through
`PayloadLocalVersioning`, `PayloadCreationService` or `PayloadUpsertService` is reached only from an endpoint
carrying `APPROVE` or a system path, or produces a `DRAFT`-status row; the legacy routes are listed as a named
exception.

**Feature flag** `PAYLOAD_APPROVAL` (`PreviewFeature`): the "`APPROVE` required to publish" gate stays off until
the draft UI ships. The capability and its migration ship without the flag, changing nothing while every writer
holds `APPROVE`.

### 3.4 API and RBAC

**Capability** ([#9798](https://github.com/OpenAEV-Platform/openaev/issues/9798)):

| Capability | Parent | Action | Meaning |
|---|---|---|---|
| `ACCESS_THREAT_ARSENALS` | — | READ, SEARCH | See every status, including drafts and rejected versions (D2) |
| `MANAGE_THREAT_ARSENALS` | `ACCESS_` | WRITE, CREATE, DUPLICATE | Save, edit and discard a `DRAFT`; publish it, which always opens a review (D13) |
| `APPROVE_THREAT_ARSENALS` 🆕 | `ACCESS_` | APPROVE 🆕 | Approve, reject; publish with no review a draft that only approvers edited; with `MANAGE_`, save directly to `APPROVED` |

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
| `PUT …/threat-arsenal/{actionId}` while `DRAFT` | `MANAGE_` (author) or `APPROVE` | Edit, rename an open draft in place; records the editor |
| `POST …/threat-arsenal/{actionId}/publish` | `MANAGE_` (author) or `APPROVE` | Number the row; status → `PENDING_APPROVAL`, or `APPROVED` when every editor holds `APPROVE` (D13) |
| `POST …/threat-arsenal/{actionId}/approve` | `APPROVE` | Status → `APPROVED` |
| `POST …/threat-arsenal/{actionId}/reject` | `APPROVE` | Reason mandatory, status → `NOT_APPROVED` |
| `POST …/threat-arsenal/{actionId}/redraft` | `MANAGE_` or `APPROVE` | New `DRAFT` row from a `NOT_APPROVED` one |
| `DELETE …/threat-arsenal/{actionId}` while `DRAFT` | `MANAGE_` (author) or `APPROVE` | Discard |
| existing `POST …/threat_arsenals/search` | `ACCESS_` | Gains a `payload_status` facet: "my drafts", "waiting for review", "rejected" |

**DTOs**: the existing `ThreatArsenalActionUpdateInput` / `…FullOutput` are reused unchanged — a draft is not a
new shape, only a new `payload_status` value and the new `payload_based_on` / approval fields on the output.
Never the entity, never `tenant_id`; the tenant is resolved in the API and passed to the services.

### 3.5 History and notifications

**History**: `content_changes` is reused, no second table, no second key.

- New actions, none of which makes a version (`madeVersion()` false): `DRAFT_SAVE` (every explicit save while
  `DRAFT`, its creation included, so drafts show up in the history as they are written and every editor is kept,
  D13), `APPROVE`, `REJECT` (with its comment), `DRAFT_DISCARD`. A `DRAFT_SAVE`, `APPROVE` or `REJECT` row is found by
  `content_change_payload_id`, since several drafts can share the cosmetic version string their row would
  otherwise be keyed by (§3.1).
- **Publish** keeps writing the existing `SAVE` row (`madeVersion()` true): nothing changes there, since publish
  is exactly `PayloadLocalVersioning.addVersion` running under the identity lock.
- Discarding a draft keeps its `content_changes` rows, `content_change_payload_id` set to null (D10).
- The History tab gains a "versions / drafts / all" filter and shows `DRAFT_SAVE`/`APPROVE`/`REJECT` rows
  alongside `SAVE`.

**Notifications**: reuses the existing `PAYLOAD` trigger, new semantic event types rather than the generic
`CREATE`/`UPDATE`:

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

### 3.6 Frontend

Paths under `openaev-front/src/admin/components/threat_arsenal/`.

| Where | Author (A) | Approver (B) |
|---|---|---|
| Action form | **Save draft** | **Save draft**, **Publish** (goes straight to `APPROVED`) |
| Action drawer | Status chip (`DRAFT`, `PENDING_APPROVAL`, `APPROVED`, `NOT_APPROVED`); **Publish** on an open draft; **New draft from this one** on a `NOT_APPROVED` row | Same, plus **Approve**, **Reject** with a reason |
| Versions tab | Only `APPROVED` versions selectable; a `NOT_APPROVED` version shows, greyed, in the history context only (§3.3) | Same, plus "waiting for review" facet and counter |
| Out-of-date draft | Warning on the draft: "A newer version exists", with **New draft from the newest version**; **Publish** asks for confirmation first | Same, also on the review screen |
| Review screen | — | The diff against `payload_based_on` and the list of editors, those without *Approve content* marked |
| Customized copy | The *"New base"* chip and the base update dialog are removed (D12) | Same |
| Delete payload dialog | "This payload has 3 drafts (1 waiting for review). They will be deleted with it." (D7) | Same |
| History tab | `DRAFT_SAVE`/`APPROVE`/`REJECT` rows, filter versions / drafts / all | Same |

- `PayloadStatusComponent` and `threatArsenalStatusUtils` gain the four new `payload_status` values; an unknown
  value still renders `-`, with no error, as today.
- Gating with the CASL ability on the new `APPROVE` action and the `PAYLOAD_APPROVAL` flag; the server stays the
  authority. Types come from `yarn generate-types-from-api`.
- No new picker component: the version select of the inject form and the Versions tab reuse their existing
  components, only their query changes (§3.3).

### 3.7 Out of scope and open questions

**Out of scope**: the approval on the factory side (reviewed pull requests, `release_approver`, §1); a tenant
setting requiring a second approver (D1); test runs of a draft (D4); gating the legacy `/api/payloads` routes (D3);
rebasing a draft or a customized copy onto a newer version (D12).

**The questions raised in §1**, with the answer this design gives:

| # | Question | Answer | Status |
|---|---|---|---|
| 1 | Does a tenant still approve **catalogue versions**, or trust the Filigran release? | Trusted: a catalogue install is created `APPROVED`, no draft (§3.3). A tenant controls them by customizing, which goes through a draft | Proposed, to confirm with product |
| 2 | Should the platform **store the factory approvals**? | Not needed by this design | Out of scope |
| 3 | What happens to an approval when a **local version is saved in place**? | A `DRAFT` row may be updated in place (§3.3); a non-`DRAFT` row never has its **content** changed in place: a hashed change always opens a new `DRAFT` or version. Only its status and approval columns are updated, by publish, approve and reject | Answered |
| 4 | Which rule applies to **collector payloads**? | Trusted service account, created `APPROVED`, no draft, as #9841 already does | Proposed, to confirm with product |
| 5 | Does the approval of a **customized copy** depend on its Filigran base? | Publishing a `CUSTOMIZE` draft follows `customize`: refused while the base is revoked (D6) | Answered |
| 6 | "Not approved" as a refusal reason in `PayloadRevocationService.refusal`, or its own service? | Its own service, `PayloadApprovalService`, read at the same three points (§3.3), to keep revocation and approval independently testable | Answered |
| 7 | Is **`payload_status`** reused for approval? | Yes, extended with four new values (§3.1) — the trade-off this design takes, see §2.2 | Answered |
| 8 | Which parts of the **prototype** are kept? | See §2.3 | Answered |

**Logged for product**, option A specifically: numbers are taken at publish, not reserved until approval, so D5, D8
and D9 do not transfer as directly as the other decisions:

| # | Question |
|---|---|
| A1 | Can a draft be created from a `NOT_APPROVED` payload? |
| A2 | How is the version managed when drafting from an older version, or from a rejected one? |
| A3 | When duplicating an `APPROVED` payload, does the copy start as a `DRAFT`, or go straight to `PENDING_APPROVAL`? |
| A4 | Does an approver need an explicit **"Copy as draft"** choice on duplicate, separate from the one-click duplicate that publishes straight to `APPROVED` (§3.3, §3.6)? Every other write path gives an approver a **Save draft** option alongside publishing directly; duplicate today does not |
| A5 | May an approver who **edited** a draft that needs review (D13) also approve it, or must another approver do it? The design allows it for now: the review covers the edits of the editors without `APPROVE` |
| A6 | With the base update removed (D12), does the `BASE_UPDATE_AVAILABLE` notification stay, to tell a copy's owner to customize the newer Filigran version again, or go with it? |
| A7 | For the editor rule (D13), are an editor's rights taken **when they saved** or **at publish**? Rights can change in between (an author promoted, an approver demoted).<br>**1. Snapshot on `payloads`** (proposal): `payload_needs_review`, set by any save without `APPROVE`; an edit made without the right is always reviewed, one boolean read at publish.<br>**2. Snapshot on each save**: a flag on the `DRAFT_SAVE` row; same outcome, the history shows which edit needs review, but a column on `content_changes`, shared with scenarios.<br>**3. Rights at publish**: nothing stored, but an author promoted before publishing skips review of their own edit, which defeats maker-checker |
