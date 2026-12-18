# Spike: payload drafts and maker-checker publication

**Status**: spike, exploration only (branch `payload-approval-draft-entity`). **Option A is the preferred option**,
reconsidered after this spike: the "numbering" con in its pros/cons table (§3) is removed by numbering only at
publish (a partial unique index excludes draft rows, tech-design.md §3.2), which was the main advantage E had
over it. **Option A is carried into [tech-design.md](./tech-design.md) §2 onward**, which is the design to
review, and into [implementation-plan.md](./implementation-plan.md) for the phased build. This spike keeps the
comparison of options, the open questions logged for product (§3), option E's decisions (§7) and checklist (§8)
as a record of the alternative considered and rejected — several of its pieces (the rebase three-way-merge
engine, §4.9; the notification triggers, §4.7) are option-agnostic and still apply to option A.

**Builds on**: [tech-design.md](./tech-design.md) §1 (payload versioning as it is on `main`), epic
[#9797](https://github.com/OpenAEV-Platform/openaev/issues/9797), the prototype reviewed in
[prototype-review.md](./prototype-review.md). What drafts reuse from the existing Threat Arsenal API and UI:
[reuse-api-ui.md](./reuse-api-ui.md).

---

## 1. The need

Two personas, one tenant:

| Persona | Rights | Can do | Cannot do |
|---|---|---|---|
| **Author** (user A) | Writes Threat Arsenal content | Create a payload, draft a new version of an existing one, edit their draft, submit it for review | Make a draft runnable (publish), approve a draft |
| **Approver** (user B) | Writes **and publishes** Threat Arsenal content (*Approve content* on top of *Manage*; a role with *Approve content* alone only reviews) | Everything A does, plus: save a new version directly, with no draft at all; publish their own draft (no second person); approve and publish A's draft; reject it with a reason | — |

"Publish" means: the content becomes a **version** (a `payloads` row with its injector contract) that injects can
select and that can run. Before publication, the content exists only as a **draft** that nothing can run.

Drafts are **visible to everyone** who can see the payload, whoever wrote them (decision 4). Seeing a
draft is not editing it: only its author and the approvers change it.

Consequences that drive the design:

1. **A draft must never run.** Not in an inject, not in an atomic testing, not through an implant fetch, not in an
   export or a scenario import on another platform, and not in a test run before review (decision 6).
2. **Every version a user makes is approved by construction**: a version exists only because someone with the
   *Approve content* right (`APPROVE`) published it. There is no "unapproved version" state to enforce at launch time.
3. **The approval is recorded**: who drafted, who published, when, and on which content. A version an approver saves
   directly has no draft; its `SAVE` history row (who, when, diff) is the record, as today.
4. **Existing behaviour is unchanged** for a tenant that does not want maker-checker: every role that writes today
   keeps publishing directly.

---

## 2. What `main` does today when a payload is saved

Path of a save from the Threat Arsenal (`PUT …/threat_arsenals/{actionId}`, `Action.WRITE`):

```mermaid
flowchart LR
  API[ThreatArsenalApi.updateAction] --> TAS[ThreatArsenalService.update]
  TAS --> PUS[PayloadUpdateService.updatePayload]
  PUS --> LV{PayloadLocalVersioning.newVersion}
  LV -->|hashed change, local payload,<br/>CATALOG preview on| NV[duplicate + addVersion<br/>number from newest version,<br/>identity.latestVersion = new row]
  LV -->|no hashed change,<br/>managed, collector, preview off| IP[updateInPlace]
  NV --> SAVE[payloadRepository.save]
  IP --> SAVE
  SAVE --> SYNC[synchroniseInjectorContractBasedOnPayload<br/>one contract per version row]
  NV -.-> CC[content_changes SAVE]
```

Facts that matter for drafts:

| Fact | Where | Consequence for drafts |
|---|---|---|
| The save computes the semver bump from an **in-memory candidate** (`PayloadChangeKind.of(current, candidate, attackPatterns)`) | `PayloadLocalVersioning` | The bump and the diff of a draft can be **previewed without writing a row** |
| A version is a `payloads` row **plus its own injector contract**, created at save | `PayloadService.synchroniseInjectorContractBasedOnPayload` | Anything stored as a `payloads` row becomes selectable unless every reader filters it |
| The Threat Arsenal and inject pickers list the contract of `identity.latestVersion` only | `InjectorContractSpecification.withLatestInstalledPayload` | A row that is not `latestVersion` is hidden from the list… |
| …but the inject form's *version* select and the Versions tab list **every** version row | `PayloadVersionService` | …so a draft stored as a version row would still be offered there |
| Rights: capability tree `ACCESS_` → `MANAGE_` → `DELETE_` / `REVOKE_THREAT_ARSENALS`; per-resource grants on the **identity** | `Capability`, `Grant` | `REVOKE` is a capability-only action (no `GRANT_TYPE` mapping in `Grant.GRANT_TYPE.fromRbacAction`). `APPROVE` follows the same pattern (§4.4) |
| The save takes a flat DTO (`PayloadUpdateInput`): ids for tags, attack patterns, domains, files (`executableFile`, `fileDropFile`) | `rest/payload/form` | Publishing a draft maps it to that input and reuses the save path as it is |

Write paths that create or change a version (all must be gated, §6): `ThreatArsenalService.create / update /
duplicate`, legacy `rest/payload/PayloadApi` (create, update, duplicate, upsert — kept for client-python),
`PayloadCustomizationService.customize / update`, `ThreatArsenalApiImporter`, `V1_DataImporter` (scenario
import with embedded payloads), `CatalogPayloadService` (catalogue install), the collector upsert.

---

## 3. Options

### Option A — a draft is a `payloads` row with a lifecycle status

Add `payload_lifecycle` (`DRAFT`, `SUBMITTED`, `PUBLISHED`, `REJECTED`) and a draft name (`payload_draft_name`,
editable, separate from `payload_name`) on `payloads`. A draft is saved through the normal path, gets a version
number and a contract, but never becomes `latestVersion`.

Johanah Lekeu worked this option out in full on branch `approval-path-same-table`; [tech-design.md](./tech-design.md)
§10 compares it with option E, row by row, and [options-comparison.md](./options-comparison.md) sums up both.

| ✅ Pros | ❌ Cons |
|---|---|
| Reuses everything: typed columns, files, contract, hash, diff, history | **Every reader must filter drafts**: version select, Versions tab, usages, move, search, export, catalogue matching, implant fetch, executor, launch checks. One forgotten reader = a draft runs |
| A draft could be test-run like any version | A draft gets a **contract**: it appears in contract searches, the inject API, the injector registration |
| | ~~Numbering: a draft takes a number at save~~ **— removed**: a partial unique index, `UNIQUE (payload_identity, payload_version) WHERE payload_status != 'DRAFT'`, lets a draft carry a cosmetic, non-unique version string and defers the real number to publish, exactly like option E (tech-design.md §3.2) |
| | On `main` a hashed change to a local payload **creates a new version** (only catalogue rows are strictly immutable, `PayloadChangeGuard`; a `@NotHashed`-only save updates in place). A draft is edited many times: `PayloadLocalVersioning` needs a "draft" exception so editing a draft does not create a version |
| | Rejected / abandoned drafts accumulate as `payloads` rows with contracts — kept deliberately, as the approval record (tech-design.md §3.1) |
| **A draft keeps an explicit, active link to the version it was created from** (`payload_based_on`, a self-referential FK, tech-design.md §3.1) — the same field answers "what is this a draft of" for display and "has the base moved since" for staleness (§A2 above) | A contract still exists for it, so it needs the enforcement read at every point the contract is reachable (tech-design.md §4.4), not just hidden from pickers |

**Open questions for product** (option A specifically — numbers are taken at save, not reserved only at
publish, so the equivalents of decisions 7/11/12 below do not transfer as-is):

| # | Question | Why it is not obvious under option A |
|---|---|---|
| A1 | Can a draft be created from a `NOT_APPROVED` payload? | Under option E a rejected *draft* never had a version number, so reworking it stays a draft (decision 11/12). Under A the rejected row **is** a numbered version; drafting from it means a new row copied from an already-numbered, rejected one — product has not said whether that is allowed, and if so what it is copied from |
| A2 | How is the version managed when drafting from an older version, or from a rejected one? | A draft takes its number at save (cons table above). Two people drafting from `1.0.0` while `1.1.0` already exists, or from a rejected version, need the same stale/rebase handling §4.3/§4.9 describe for option E — but there numbering is deferred to publish, so nothing is "taken" until one wins. Under A, numbers are assigned immediately, so what happens to the ones never published is a product question, not just an engineering detail |
| A3 | When duplicating an `APPROVED` payload, does the copy start as a `DRAFT`, or go straight to `PENDING_APPROVAL`? | Every other create/edit path decides this from whether the acting user holds the approval right (tech-design.md §3.3) — but duplication has not been asked of product specifically, and option A's "a draft is a numbered row" makes the two answers behave differently (a `DRAFT` copy is invisible to pickers; a `PENDING_APPROVAL` one already shows as a version awaiting review) |

### Option E — a typed "mirror" entity: a mutable payload with no version and no contract

A second JPA model with the **same columns as `payloads`** and its child tables, but no version number, no
injector contract, and editable at will. Publishing maps the draft to the save input and runs the normal save,
as the approver.

What "the same model" covers on `main`:

| `payloads` side | Mirror needed |
|---|---|
| `payloads`, **single table** for 6 subclasses (`Command`, `Executable`, `FileDrop`, `DnsResolution`, `NetworkTraffic`, `AiAttack`), discriminator `payload_type` | `payload_drafts` with the same discriminator and a parallel class tree (`CommandDraft`…), or the type-specific fields in shared `@Embeddable`s |
| Columns as arrays / JSON (`platforms`, `arguments`, `prerequisites`, `expectations`, …) | Same columns, same types |
| `executable_file`, `file_drop_file` → `documents` | Same FKs: a real FK keeps the uploaded document alive until publish |
| `detection_remediations` (→ collector type) | `payload_draft_detection_remediations` |
| `output_parsers` → `contract_output_elements` → `regex_groups` (three levels) | Three mirror child tables |
| Tags, attack patterns, domains: **on the injector contract**, not on the payload | Three join tables on the draft (a draft has no contract) |
| Draft-only state | **name** (editable, §4.1), status, author, reviewer, comment, the version it was copied from, published version |

Two ways to write the mirror in Java:

1. **Shared mapped superclass**: extract the columns into `@MappedSuperclass PayloadContent`, extended by `Payload`
   and `PayloadDraft`. Java's single inheritance makes the subclass fields (`Command.content`,
   `Executable.executableFile`…) hard to share: they move into `@Embeddable`s or are duplicated. Touches `Payload` itself: a large refactor
   of a class under active work.
2. **Independent copy** (chosen, decision 0) + a mapper `PayloadDraft → save input`, with a reflection test that
   fails when a `@Hashed` field of `Payload` (or a subclass) has no counterpart on the draft. The same idea as the
   existing test that fails on a field with neither `@Hashed` nor `@NotHashed`.

| ✅ Pros | ❌ Cons |
|---|---|
| **A draft cannot run, by construction**: no `payloads` row, no contract. No reader of `payloads` changes, no new enforcement point | **A second copy of the payload model**: about 8 tables and 6 subclasses, kept in step with every change to `payloads` |
| **Schema changes are plain SQL**: a migration that adds, renames or converts a `payloads` column does the same on `payload_drafts` in the same file. With the same column names on both tables (§4.1), one statement applies to both | Every child-table rule (cascade, ordering, `@Hashed(order = OBJECTS)`) duplicated |
| Typed columns and real FKs: a deleted tag or document is caught by the DB (FK), not discovered at publish | Tenant isolation, statement inspector and isolation tests for each new tenant table |
| Numbering, content hash, contract, `content_changes` and grants stay exactly as on `main`: they happen at publish. Content columns keep the **same constraints** as on `payloads` (`NOT NULL` included), since a draft is always complete | A draft is validated like a version at every save (decision 8): no half-filled draft can be kept, so an author cannot save a work in progress that misses a required field |
| Every version that went through a draft keeps its draft row: the **approval record** comes for free (author, publisher, dates, comment). Direct saves by an approver need none | A draft cannot be test-run on an agent before approval (decision 6: by design) |
| Several drafts per payload, named, without consuming version numbers. Rejected drafts are kept without touching versions | The publish step still maps the draft to the save input: a mapper to keep complete (covered by the reflection test) |
| The diff and bump preview read like a payload (`PayloadChangeKind` on a candidate built from the draft) | |

**Variant E′ — same table, draft rows**: store drafts in `payloads` itself (same class, `payload_version` null, a
`payload_is_draft` flag, a `payload_draft_name`, no contract). There's no copy of the model, but it brings back
option A's main risk: every query by identity (`findAllVersionsByTenantIdAndPayloadId`, usages, numbering from the
newest version, catalogue matching, export) must exclude drafts. It also breaks `NOT NULL` on `payload_version`.

> **Dropped options.**
>
> - **B — a separate `payload_drafts` table holding the content as JSON** (what the prototype does). Every later
>   change to the payload model (a renamed field, a new required field, a field moved to a child table, a type
>   change) would need a migration that **rewrites JSON documents** in Java, one shape version at a time, with no
>   DB constraint to catch a mistake. Typed columns (E) turn the same change into plain SQL.
> - **C — no draft, an approval status on each version** and **D — the prototype's hybrid** (JSON drafts, then a
>   pending version waiting for approval). Both approve a version **after** it exists; the need is that A cannot
>   publish at all. The prototype is still reviewed in [prototype-review.md](./prototype-review.md) for the parts
>   worth reusing.

### Rebase a draft onto another version, in every option

Whatever the storage, a draft is written against one version (its base) while other versions keep being published.
Every option needs a way to **bring a draft onto another version** of the same payload, keeping what the draft
changed, taking what the other version changed, and letting the user settle the fields both changed (decision 20).

The engine is the same in every option, and `main` already has it for customized copies: `PayloadCustomizationMerge`
compares three canonical trees (`PayloadChangeKind.since(base, [target, mine])`) and marks each field
`TAKE_APPLIED`, `KEEP_MINE` or `CONFLICT`; the user settles each conflict with a `MergeChoice` (`KEEP_MINE`,
`TAKE_APPLIED`, `EDIT`). For a draft: **base** = the version the draft was copied from, **target** = the version
chosen, **mine** = the draft. Only where the draft lives, and so how it is read and rewritten, differs:

| Option | Read "mine" | Write the result |
|---|---|---|
| A — draft row in `payloads` | The draft row itself | Rewrite the draft row; `PayloadLocalVersioning`'s "draft" exception must also cover it, or the rebase makes a version |
| E — `payload_drafts` | A candidate `Payload` built from the draft by `PayloadDraftMapper`, never persisted | Rewrite the draft row and its child rows; move its base columns to the target (§4.9) |
| E′ — draft row in `payloads`, no contract | The draft row itself | Rewrite the draft row, as in A |

### Recommendation

**Option A, reconsidered.** The reason E was first preferred — a draft could not accidentally become reachable,
and numbering was clean — holds only against the *naive* reading of A. Once version numbering is deferred to
publish (the partial unique index above), A's remaining cost is a closed, enumerable list of readers to teach
about `DRAFT` (tech-design.md §3.5), not an open-ended one, because `Payload` rows are only ever read through a
small set of services (backend.instructions.md layering) — the same property that made E's "every reader must
filter drafts" con sound worse than it is. Against that, A keeps everything E would have had to duplicate:
typed columns, files, the content hash, the diff engine, the history mechanism, one validation path, one model
to evolve. It also makes the explicit `payload_based_on` link cheap: a self-referential FK on the same table,
instead of a cross-model FK from a mirror entity into `payloads`.

E's reusable pieces are not discarded: the three-way rebase/merge engine (§4.9, built on
`PayloadCustomizationMerge`) and the notification trigger analysis (§4.7) are option-agnostic and are carried
into option A's implementation plan as-is. What does not carry over is the mirror model itself (§4.1) and
anything that depended on a draft having no `payloads` row (the "cannot run by construction" guarantee, §4
intro) — option A gets the same guarantee a different way: enforcement reads the approval status at the same
points revocation already does (tech-design.md §4.4), rather than from the absence of a row.

---

## 4. Option E in detail

### 4.1 Data model

```mermaid
erDiagram
  payload_identities ||--o{ payloads : "versions"
  payload_identities ||--o{ payload_drafts : "drafts of"
  payloads ||--o{ payload_drafts : "copied from (exact version)"
  payloads ||--o| payload_drafts : "published as"
  payload_drafts ||--o{ payload_drafts : "new draft from a rejected one"
  payload_drafts |o--o{ content_changes : "history events (4.8)"
  users ||--o{ payload_drafts : "author / reviewer"
  documents ||--o{ payload_drafts : "executable / file drop"
  payload_drafts ||--o{ payload_draft_detection_remediations : ""
  payload_drafts ||--o{ payload_draft_output_parsers : ""
  payload_draft_output_parsers ||--o{ payload_draft_contract_output_elements : ""
  payload_draft_contract_output_elements ||--o{ payload_draft_regex_groups : ""
  payload_drafts }o--o{ tags : "payload_drafts_tags"
  payload_drafts }o--o{ attack_patterns : "payload_drafts_attack_patterns"
  payload_drafts }o--o{ domains : "payload_drafts_domains"

  payload_drafts {
    varchar payload_draft_id PK
    varchar tenant_id "TenantBase, not null"
    varchar payload_type "discriminator, same values as payloads"
    varchar payload_name "not null, as on payloads"
    text payload_description
    text_array payload_platforms
    varchar payload_cleanup_executor
    text payload_cleanup_command
    bool payload_elevation_required
    json payload_arguments "not null, as on payloads"
    json payload_prerequisites "not null, as on payloads"
    text_array payload_expectations
    json payload_expected_security_platforms
    varchar payload_execution_arch "not null, as on payloads"
    varchar command_executor "Command"
    text command_content "Command"
    varchar executable_file FK "Executable"
    varchar file_drop_file FK "FileDrop"
    varchar dns_resolution_hostname "DnsResolution"
    varchar network_traffic_ip_src_etc "NetworkTraffic, 5 columns"
    varchar ai_attack_etc "AiAttack, 6 columns"
    varchar draft_identity FK "null = draft of a new payload, ON DELETE CASCADE"
    varchar draft_origin "NEW, NEW_VERSION, DUPLICATE, CUSTOMIZE, IMPORT"
    varchar draft_copied_from FK "exact payloads version row the content was copied from, null for NEW, ON DELETE SET NULL"
    varchar draft_copied_from_version "its number, e.g. 1.1.0, kept if the row is deleted"
    text draft_copied_from_content_hash "its content hash at copy time"
    varchar draft_name "editable label, not null, duplicates allowed"
    varchar draft_status "DRAFT, SUBMITTED, REJECTED, PUBLISHED"
    varchar draft_author FK
    varchar draft_reviewer FK "who published or rejected"
    text draft_review_comment "mandatory on reject"
    varchar draft_published_payload FK "version row created at publish"
    varchar draft_rejected_from FK "the rejected draft this one was started from"
    timestamptz draft_created_at
    timestamptz draft_updated_at
    timestamptz draft_submitted_at
    timestamptz draft_reviewed_at
  }
```

Notes:

- **Content columns keep the names of `payloads`** (`payload_name`, `command_content`, …); only the draft's own
  state uses a `draft_` prefix. A migration that touches a `payloads` column runs the same statement on
  `payload_drafts`, and the mapper and the reflection test compare by name.
- **Not mirrored**, because they belong to a version or to the identity: `payload_version`, `payload_content_hash`,
  `payload_status`, `payload_identity`, `payload_base`, grants, origin (`external_id`, `source`, `collector_type`,
  on the identity).
- **Child tables** (`payload_draft_detection_remediations`, `…_output_parsers`, `…_contract_output_elements`,
  `…_regex_groups`) copy the columns of their `payloads` counterparts, with the FK to the draft instead of the
  payload, and `ON DELETE CASCADE`.
- **Tags, attack patterns, domains**: join tables on the draft, because on a version they sit on its injector
  contract and a draft has none. Real FKs: deleting a tag removes it from drafts, as it does from contracts.
- **Tenant tables**: every new table has `tenant_id` not null and follows the `add-tenant-table` skill (scoped
  entrypoints, statement inspector, two-tenant isolation test).
- **The draft always pinpoints the version it was copied from**, whatever the way it was started:

  | `draft_origin` | Started by | `draft_identity` | `draft_copied_from` | At publish |
  |---|---|---|---|---|
  | `NEW` | Create a new payload | null | null | Creates the identity and `1.0.0` |
  | `NEW_VERSION` | Edit an existing payload | the payload's identity | the version being edited (any, not only the latest) | New version of the same identity; stale check against the newest (§4.3) |
  | `DUPLICATE` | Duplicate a payload | null | the version duplicated, from another identity | New identity `1.0.0`; no link kept on `payloads`, the draft row is the only trace |
  | `CUSTOMIZE` | Customize a catalogue payload | null | the Filigran version | New identity `1.0.0` with `payloads.payload_base` = `draft_copied_from` (as `customize` does today) |
  | `IMPORT` | Import by a user without `APPROVE` (decision 7) | null | null (the file is the source; its name is kept in the draft name) | Creates the identity and `1.0.0`, as `NEW` |

  Three columns together pinpoint it. `draft_copied_from` is the FK to the exact row.
  `draft_copied_from_version` keeps the number when that row is deleted (the FK is `ON DELETE SET NULL`; only the
  legacy delete route can remove an unused local version). `draft_copied_from_content_hash` tells whether the
  content has changed since the copy (an in-place `@NotHashed` save, §1.3 of the tech design).
  A draft started from a **rejected draft** copies its `draft_origin` and the three columns. The rejected draft is
  linked separately through `draft_rejected_from`, so every round of a chain still points to the same original
  version.
- **`draft_identity` null** = the draft of a payload that does not exist yet. At publish, the identity and version
  `1.0.0` are created by the normal create path, and `draft_identity` is filled.
- **No change to `payloads`**. Optionally `payloads.payload_published_by` / `payload_published_at` for a fast
  "approved by" column in lists; the source of truth stays the draft row (`draft_published_payload`).
- **Grandfathering**: existing versions have no draft row; they are published, as today. Neither do versions an
  approver saves directly (decision 1).
- **A rejected draft is final**: it is never edited again. A or B start a **new draft from it** (§4.2), which copies
  its content and points back to it through `draft_rejected_from`. The chain of drafts shows each review round:
  what was rejected, why, and what changed in the next draft.
- **Draft name**: `draft_name` is a label for people, **not content**: it is not mirrored from `payloads`, never
  copied into the version at publish (the version keeps `payload_name`), and never part of the content hash.
  - **Required**, trimmed, 1 to 255 characters.
  - **Default** when the draft is created, and editable at once in the same dialog:

    | `draft_origin` | Default name |
    |---|---|
    | `NEW` | the payload name typed, else "New payload draft" |
    | `NEW_VERSION` | "Draft from v1.1.0" |
    | `DUPLICATE` | "Copy of *Source* v1.1.0" |
    | `CUSTOMIZE` | "*Source* (customized) v1.1.0" |
    | `IMPORT` | "*Imported name* (Import)", as the import names the payload today |
    | From a rejected draft | "*Rejected name* (2)", then (3)… |

  - **Not unique** (decision 17): two drafts may carry the same name, and nothing checks it, so there
    is no unique index and no `409`. Drafts are told apart by their id, status, author, date and copied-from
    version, which the Drafts section shows next to the name. The defaults above only help people pick a name.
  - **Editable** independently of the content (§4.2), so renaming never makes a content change.
- **Retention**: `PUBLISHED` and `REJECTED` rows are the review history and are kept (decision 19). Only `DRAFT`
  rows (never submitted, or withdrawn) can be deleted one by one. Deleting the payload deletes **all** its drafts,
  whatever their status (`draft_identity` FK `ON DELETE CASCADE`, decision 10); the UI asks for confirmation first
  (§4.6).

### 4.2 Lifecycle

```mermaid
stateDiagram-v2
  [*] --> DRAFT : save draft (A or B)
  DRAFT --> DRAFT : edit (author, or approver)
  DRAFT --> DRAFT : rebase onto another version (author, or approver)
  SUBMITTED --> SUBMITTED : rebase (approver)
  DRAFT --> SUBMITTED : submit for review (author)
  SUBMITTED --> DRAFT : withdraw (author)
  SUBMITTED --> PUBLISHED : approve and publish (approver)
  SUBMITTED --> REJECTED : reject with a reason (approver)
  REJECTED --> [*] : kept read-only
  REJECTED --> DRAFT : new draft from it, a new row (A or B)
  DRAFT --> PUBLISHED : publish directly (approver, own draft)
  DRAFT --> [*] : delete
  PUBLISHED --> [*]
```

| Transition | Who | Rule |
|---|---|---|
| Save draft | `CREATE` (new payload) or `WRITE` on the identity | **Full validation** of a normal save at every save (required fields, arguments, architecture), the same validation as a direct save: a draft is always complete (decision 8). Nothing is written to `payloads` |
| Edit | The author while `DRAFT`; an approver while `DRAFT` or `SUBMITTED` | A `SUBMITTED` draft is frozen for its author: withdraw first. `REJECTED` and `PUBLISHED` are never edited |
| Rename | The author or an approver, while `DRAFT` or `SUBMITTED` (a rename does not touch the content, so the author may rename a submitted draft without withdrawing it) | Name only; the content and the status do not change. `REJECTED` and `PUBLISHED` keep the name they had, which the history quotes |
| New draft from a rejected draft | A (`WRITE` on the identity, or `CREATE` for a new payload) or B (`APPROVE`), not only the original author | Creates a new `DRAFT` row: content and child rows deep-copied, same `draft_origin` and `draft_copied_from` (the original version), `draft_rejected_from` = the rejected draft, author = the caller, name `"<name> (2)"` by default. The rejected draft stays `REJECTED`, with its comment. The new draft is submitted like any other; publish checks that the version it was copied from is still the newest (§4.3) |
| Rebase onto another version (§4.9) | The author while `DRAFT`; an approver while `DRAFT` or `SUBMITTED`, as for an edit | Three-way merge with conflict resolution; the draft's base moves to the chosen version. `REJECTED` and `PUBLISHED` are never rebased: start a new draft from a rejected one, then rebase it |
| Submit | The author | No new validation: the draft was validated when saved. Records `submitted_at`; sends `DRAFT_SUBMITTED` (§4.7) |
| Approve and publish | `APPROVE` capability | Maps the draft to the save input and runs the normal save (§4.3), as the approver |
| Reject | `APPROVE` capability | Comment mandatory; sends `DRAFT_REJECTED` (§4.7) |
| Publish own draft | `APPROVE` capability | The need says B may skip a second person (decision 1). Recorded with `author = reviewer` so the audit shows a self-approval |
| Direct save (no draft) by an approver | `CREATE` / `WRITE` **and** `APPROVE` (a pure reviewer, without `MANAGE_`, cannot) | The save path of `main`, unchanged: no draft row is created. The version is recorded by its `SAVE` row in `content_changes`, with `content_change_draft` null (decision 1) |

### 4.3 Publish

```mermaid
sequenceDiagram
  actor B as Approver
  participant API as ThreatArsenalDraftApi
  participant DS as PayloadDraftService
  participant US as PayloadUpdateService / ThreatArsenalService
  participant DB as payloads, contracts, content_changes

  B->>API: POST …/drafts/{draftId}/publish
  API->>DS: publish(tenant, draftId, reviewer)
  DS->>DS: lock the identity (findForUpdateById)
  DS->>DS: NEW_VERSION only, stale check: copied_from still the newest?<br/>its content hash unchanged?
  alt stale
    DS-->>API: 409 DRAFT_STALE (newest version, diff)
  else up to date
    DS->>DS: PayloadDraftMapper: draft -> PayloadUpdateInput / create input
    DS->>US: updatePayload(copied_from, input) / create(input) / customize
    US->>DB: new version row + contract + SAVE change
    DS->>DS: status PUBLISHED, reviewer, published_payload
    DS-->>API: the new version
  end
```

- **Mapping**: the draft maps to the same `PayloadUpdateInput` (or create input) the UI sends today, so validation,
  numbering, hashing, contract sync and history are exactly those of `main`. The ids it holds are FKs, so they still
  exist at publish.
- **Stale draft**: on `main`, saving from an older version numbers after the newest one but starts from the older
  content, so the newer content is lost. A draft makes that likely (A drafts from `1.1.0`, B publishes `1.2.0`
  meanwhile). Publish refuses it with `409 DRAFT_STALE`, naming the newest version, and the UI offers to **rebase**
  the draft onto it (§4.9); the rebased draft is then published as usual.
- **No hashed change**: publishing a draft that only changes `@NotHashed` fields updates the copied-from row
  in place (as on `main`). The draft is still `PUBLISHED`, with `draft_published_payload = draft_copied_from`.
- **Who is the author of the version**: the drafter (decision 3). `payload_author_user` is the draft's
  `draft_author` (A), even when an approver edited the draft during review; the publisher is `draft_reviewer` on the
  draft row, and the user of the `SAVE` history row (the person who performed the publish).

### 4.4 Rights

| Capability | New? | Parent | Actions | Meaning |
|---|---|---|---|---|
| `ACCESS_THREAT_ARSENALS` | — | — | READ, SEARCH | See published versions and **every draft**, whoever wrote it |
| `MANAGE_THREAT_ARSENALS` | changed meaning | `ACCESS_` | WRITE, CREATE, DUPLICATE | **Draft**: create, edit, submit, withdraw, delete own drafts |
| `APPROVE_THREAT_ARSENALS` | 🆕 | `ACCESS_` (sibling of `MANAGE_`) | APPROVE | Publish (own or others' drafts), reject, edit or rename a draft in review; with `MANAGE_` too, save a version directly |
| `DELETE_THREAT_ARSENALS`, `REVOKE_THREAT_ARSENALS` | — | `MANAGE_` | DELETE, REVOKE | Unchanged |

- **Built like `REVOKE_THREAT_ARSENALS`**: one enum entry with the child constructor and a single pair,
  `APPROVE_THREAT_ARSENALS(ACCESS_THREAT_ARSENALS, pair(ResourceType.THREAT_ARSENAL, Action.APPROVE))`, plus a new
  `Action.APPROVE`. Unlike `REVOKE`, its parent is **`ACCESS_`, not `MANAGE_`**: a role saved with a capability also
  gets its ancestors (`Capability.resolveWithParents`, called by `TenantRoleService`), so under `MANAGE_` ticking
  *Approve content* would also tick *Manage*, against Task 0
  ([#9798](https://github.com/OpenAEV-Platform/openaev/issues/9798): "ticking it also ticks *Access threat arsenal*").
  Under `ACCESS_`, a pure reviewer role (approve, no authoring) is possible, and ticking *Manage* never ticks
  *Approve content*, since parents do not pull their children.
- `Action.APPROVE` is **capability-only**, like `REVOKE`: no per-resource grant gives it
  (`Grant.GRANT_TYPE.fromRbacAction` has no case for it). Per-resource `PLANNER` grants on an identity still decide
  **which** payloads an author may draft.
- `BYPASS` approves without the capability, and the default *Manager* role of a new tenant includes
  `APPROVE_THREAT_ARSENALS` (Task 0).
- **Migration**: every tenant role holding `MANAGE_THREAT_ARSENALS` or `DELETE_THREAT_ARSENALS` gets
  `APPROVE_THREAT_ARSENALS` (and `ACCESS_` if missing), so nothing changes until an admin removes it from the authors'
  roles. Platform roles are not touched. No tenant setting: the capability is the switch.
- Legacy `ACCESS/MANAGE/DELETE_PAYLOADS` (client-python, deprecated): `PUT/POST /api/payloads/**` publish
  directly and **stay unchanged for now** (decision 5): they do not require `APPROVE`. This is a
  known bypass of the review: a user holding the legacy `MANAGE_PAYLOADS` capability can still publish through
  client-python. It closes when those routes are removed or gated later.

### 4.5 API (tenant routes, new `io.openaev.api.threat_arsenal.draft`)

| Route | Capability / grant | Purpose |
|---|---|---|
| `POST …/threat_arsenals/drafts` | CREATE | Draft of a new payload |
| `POST …/threat_arsenals/{actionId}/drafts` | WRITE on `actionId` | Draft of a new version, its content copied from that version |
| `GET …/threat_arsenals/{actionId}/drafts` | READ on `actionId` | Every draft of the payload, whoever wrote it |
| `POST …/threat_arsenals/drafts/search` | SEARCH | Every draft of the tenant the user can read, filterable: review queue (`status = SUBMITTED`), "my drafts" (`author = me`), by payload, by status |
| `GET …/threat_arsenals/drafts/{draftId}` | READ | Draft content, for any reader of the payload. A draft of a new payload (no identity yet) is readable with `ACCESS_THREAT_ARSENALS` |
| `GET …/threat_arsenals/drafts/{draftId}/changes` | READ | Diff against the version it was copied from and the bump it will make (`PayloadChangeKind` on a candidate built from the draft) |
| `PUT …/threat_arsenals/drafts/{draftId}` | WRITE (author) or APPROVE | Edit the content (and the name, in the same call) |
| `GET …/threat_arsenals/drafts/{draftId}/rebase?target={payloadId}` | READ | Rebase preview (§4.9): every field either side changed, with base / target / draft values, its status (`TAKE_APPLIED`, `KEEP_MINE`, `CONFLICT`) and the draft's `draft_updated_at`. Writes nothing. `target` defaults to the newest version |
| `POST …/threat_arsenals/drafts/{draftId}/rebase` | WRITE (author) or APPROVE | Apply: `{ target, choices: { block: KEEP_MINE \| TAKE_APPLIED \| EDIT }, edits, draft_updated_at }`. `400` when a conflict has no choice; `409` when the draft or the target changed since the preview |
| `PUT …/threat_arsenals/drafts/{draftId}/name` | WRITE (author) or APPROVE | Rename only: `{ "draft_name": "…" }`; allowed on a `SUBMITTED` draft; no uniqueness check |
| `POST …/threat_arsenals/drafts/{draftId}/submit`, `/withdraw` | WRITE (author) | Review hand-off |
| `POST …/threat_arsenals/drafts/{draftId}/publish` | APPROVE | Approve and publish |
| `POST …/threat_arsenals/drafts/{draftId}/reject` | APPROVE | Reject with a reason |
| `POST …/threat_arsenals/drafts/{draftId}/redraft` | WRITE on the identity (CREATE for a new payload) or APPROVE | New draft from a `REJECTED` draft (refused on any other status) |
| `DELETE …/threat_arsenals/drafts/{draftId}` | WRITE (author) or APPROVE | Delete a `DRAFT` (rejected and published drafts are kept as history) |
| existing `POST/PUT …/threat_arsenals[/{actionId}]`, `/duplicate` | + APPROVE | Direct save as today, no draft row |

Controllers return DTOs (`PayloadDraftOutput`, whose content is the existing `ThreatArsenalActionFullOutput`), never
the entity; `tenant_id` never in the response; the tenant is
resolved in the API layer and passed to `PayloadDraftService`. The draft input reuses the shape of the action
update input, so the edit form is the same for a draft and a direct save.

### 4.6 Frontend (Threat Arsenal)

Which existing components each row reuses, and what is new: [reuse-api-ui.md](./reuse-api-ui.md) §3.

| Where | Author (A) | Approver (B) |
|---|---|---|
| Action form (create / edit) | **Save draft**, **Submit for review** | **Save draft**, **Publish** |
| Action drawer | **Drafts** section: name (**Rename** on open drafts: a new control, none exists yet, reuse-api-ui.md §3), status chip (Draft / In review / Rejected + reason), **"Copied from vX"** (link to that version, or "vX, deleted"), author, date; **New draft from this one** on a rejected draft | Same, plus **Review** on submitted drafts |
| Rebase dialog (§4.9) | **Update from another version** on an open draft that has a base (not on `NEW` / `IMPORT` drafts), and on a `409 DRAFT_STALE` at publish: pick the version (newest by default), see the fields merged on their own, settle each conflict (mine / theirs / edit), apply | Same, also on a submitted draft under review |
| Review screen | — | Diff with the version it was copied from (reuse the Versions tab "changes" view), expected bump (`1.1.0 → 1.2.0`), **Approve and publish** / **Reject** (reason) |
| Threat Arsenal list | "Has a draft" marker on the card | Filter / counter "Waiting for review" |
| Delete payload dialog | When the payload has drafts, the confirmation says so before anything is deleted: "This payload has 3 drafts (1 in review). They will be deleted with it." The user confirms or cancels; with no draft, the dialog is unchanged | Same |
| History tab | Draft events next to versions (§4.8): created, submitted, withdrawn, rejected (reason), redrafted, discarded; the published version shows "published by B from draft *X* (drafted by A)"; filter versions / drafts / all | Same |

UI gating with the existing CASL ability on the new `APPROVE` action; the server stays the authority.

### 4.7 Notifications

**Need**: a live trigger on payloads is told what happens to their drafts: created, updated, submitted, rejected,
approved and published.

**What `main` has**: a `PAYLOAD` trigger (`NotificationResourceCatalog.PAYLOAD` → `Payload.class`) receives:

- `CREATE` / `UPDATE` / `DELETE`, sent by `NotificationEngineListener` for every `Payload` row the
  `ModelBaseListener` sees change;
- semantic events (`REVOKED`, `REVOCATION_LIFTED`, `BASE_UPDATE_AVAILABLE`), sent after commit by a listener
  through `ContentNotifier` → `NotificationEngineService.handleEventWithMessage`, with their own message.

A `PayloadDraft` is not a `Payload`: saving a draft sends no `CREATE` / `UPDATE`, so a subscriber of "payload
created" never hears of drafts. Draft events are semantic events on the same `PAYLOAD` resource type.

**Events**: new `NotificationTriggerEventType` values, limited to `ResourceType.PAYLOAD`.

| Event | Sent on (§4.2) | Message, e.g. |
|---|---|---|
| `DRAFT_CREATED` | Save of a new draft, new draft from a rejected one | `[payload] Mimikatz v1.2.0: draft "Fix args" created by A` |
| `DRAFT_UPDATED` | Explicit save, rename, rebase (never an autosave) | `… draft "Fix args" updated by A` |
| `DRAFT_SUBMITTED` | Submit | `… draft "Fix args" submitted for review by A` |
| `DRAFT_REJECTED` | Reject | `… draft "Fix args" rejected by B: <comment>` |
| `DRAFT_PUBLISHED` | Approve and publish, publish own draft | `… draft "Fix args" approved by B, published as v1.3.0` |

- Approval and publication are one step (§4.2), so one event; they split only if approval becomes a step of its
  own. Withdraw and discard send nothing.
- A draft of a payload that does not exist yet has no version: its message names the draft only, e.g.
  `[payload] New draft "Fix args" created by A` (`ContentNotification.named()` gives name + version, so draft
  events build their own text).
- `DRAFT_UPDATED` is sent although draft edits are not recorded in the history (decision 14).

**Sending**: a `PayloadDraftNotificationListener` (`@TransactionalEventListener`, on the
`notificationEngineExecutor`) receives the draft service's domain events after commit and hands them to
`ContentNotifier`, as `PayloadRevocationNotificationListener` does. A rolled back transition sends nothing.

**Which id the event carries**, and so which triggers it reaches: the engine matches an instance trigger on the
id, and a filtered trigger by running its filter on `Payload` with that id.

| `draft_origin` | `entityId` | All payloads, no filter | Filtered | One payload |
|---|---|---|---|---|
| `NEW_VERSION` | The version the draft is based on (`draft_copied_from`) | Yes | Yes, on that version | Yes |
| `NEW`, `IMPORT`, `DUPLICATE`, `CUSTOMIZE` | The draft id: no payload exists yet | Yes | No: no `Payload` row has the draft id, a filter describes a payload's content and a draft is not one yet | No: nothing to subscribe to before publish |
| Any, `DRAFT_PUBLISHED` | The version just published (`1.0.0` for a new payload) | Yes | Yes | Yes |

For `DUPLICATE` / `CUSTOMIZE`, the subscribers of the source payload are not told of a draft that will become
another payload.

**Recipients**: nobody is notified by default. An approver subscribes to `DRAFT_SUBMITTED`, an author to
`DRAFT_REJECTED` and `DRAFT_PUBLISHED`. The engine keeps the recipients who hold READ on payloads
(`NotificationRecipientFilter`); for `PAYLOAD` this is a capability check that loads no object, so a draft id
works, and the digest re-checks the same way. Every user sees drafts (decision 4), so no new check. The trigger
form lists the event types of a resource type through `supports()`: the new events appear under Payload with no
form change, their labels and colours go in `notificationUtils.tsx`.

**Blocker on `main`, for every `PAYLOAD` event** (read in code, to confirm with a test): READ on
`ResourceType.PAYLOAD` resolves to the deprecated `ACCESS_PAYLOADS`, which migration
`V5_09__Migrate_Payload_To_Threat_Arsenal` replaced with `ACCESS_THREAT_ARSENALS` in every role: only admins and
BYPASS holders pass. Fix on `main`, before drafts: check payload events on the threat arsenal right, as
`CATALOG_SYNC` is checked on `CATALOG` (`NotificationResourceCatalog.getAccessResourceType`). `THREAT_ARSENAL`
grants are keyed by injector contract id, so a user holding only a grant, without the capability, stays dropped:
acceptable for drafts, which decision 4 gives to every user holding the capability.

**Link**: a `NotificationEventRecord` keeps one resource id, and a `PAYLOAD` notification opens `?payload=<id>`.
For a `NEW_VERSION` draft this opens the payload, which lists its drafts; for the other origins the id is a
draft's, which `?payload=` cannot open, so the frontend builds the link from the event type (`DRAFT_*` opens the
draft). Alternative: a second, nullable id on the record for the draft.

**To settle with the trigger work, not with drafts**:

- **Follow one payload**: a `Payload` id is a version id, so an instance trigger on a payload follows one
  version and stops at the next save. It must store the identity id, and the matching resolve a version id to
  its identity. Until then, a subscriber of one payload hears of a draft only while the draft is based on the
  version subscribed to.
- **Two events at publish**: publishing inserts a `Payload` row, which also sends `CREATE`. A subscriber of both
  gets two notifications, the `DRAFT_PUBLISHED` one saying more. Accepted; publish could skip `CREATE` if not.

### 4.8 History of drafts on the payload

**Need**: the payload's **History** tab shows what happened to its drafts (created, submitted, withdrawn, rejected,
published, discarded…), next to the installs, saves and revocations it already shows.

**What `main` has**: one `content_changes` row per event (`ContentChange`), written by `ContentChangeListener` from a
`ContentChanged` event published in the transaction (`ContentChangePublisher`). The History tab
(`ContentHistoryService.payloadHistory`) reads it by tenant + type + **content id = the identity id** for a local
payload (repository + external id for a catalogue one). Columns: type, repository, external id, content id,
**version (not null)**, action, mode (`MANUAL` / `AUTO`), user, date. `Action` today: `INSTALL`, `UNINSTALL`,
`REVOKE`, `LIFT_REVOCATION`, `UPDATE`, `ROLLBACK`, `SAVE`. Each action says whether it made a version
(`madeVersion()`, which drives the diff shown in the tab).

**Reuse `content_changes`**, rather than adding a second history table that the tab would have to merge.

| Change to `content_changes` | Why |
|---|---|
| New `Action` values, all `madeVersion() = false`: `DRAFT_CREATE`, `DRAFT_SUBMIT`, `DRAFT_WITHDRAW`, `DRAFT_REJECT`, `DRAFT_REDRAFT` (new draft from a rejected one), `DRAFT_REBASE`, `DRAFT_RENAME`, `DRAFT_DISCARD`, `DRAFT_PUBLISH` (a publish that makes no version) | One row per lifecycle transition of §4.2 |
| `content_change_draft` FK → `payload_drafts`, nullable, `ON DELETE SET NULL` | Links the event to its draft, and the `SAVE` row of a published version to the draft it came from |
| `content_change_draft_name` | The draft's name **at the time of the event**: the history stays right after a rename or a discard |
| `content_change_comment` | The reject reason (also usable for a revocation reason later) |
| `content_change_version` becomes **nullable** | A draft of a new payload has no version yet; for the others it holds `draft_copied_from_version` ("draft from v1.1.0") |

What each lifecycle step writes:

| Step (§4.2) | Row written | Version column | Shown in the History tab as |
|---|---|---|---|
| Save draft (first time) | `DRAFT_CREATE` | copied-from version, or empty | "A created draft *Fix timeout* from v1.1.0" |
| Edit | — (not recorded, decision 14) | | the draft shows last edited by / at |
| Rebase | `DRAFT_REBASE`, the old base in the comment ("from v1.1.0") | the **new** base version | "A rebased *Fix timeout* from v1.1.0 onto v1.2.0 (2 conflicts settled)" |
| Rename | `DRAFT_RENAME`, old name in the comment, new name in `content_change_draft_name` | copied-from version | "A renamed *Draft from v1.1.0* to *Fix timeout*" |
| Submit | `DRAFT_SUBMIT` | copied-from version | "A submitted *Fix timeout* for review" |
| Withdraw | `DRAFT_WITHDRAW` | copied-from version | "A withdrew *Fix timeout*" |
| Reject | `DRAFT_REJECT` + comment | copied-from version | "B rejected *Fix timeout*: *timeout too short*" |
| New draft from a rejected one | `DRAFT_REDRAFT` on the new draft | copied-from version | "A started *Fix timeout (2)* from rejected *Fix timeout*" |
| Approve and publish / publish own draft | the existing `SAVE` row, with `content_change_draft` set | the **new** version | "B published v1.2.0 from *Fix timeout* (drafted by A)", with the diff as today |
| Publish with only `@NotHashed` changes (the version is updated in place, `main` writes no `SAVE`) | `DRAFT_PUBLISH` | the version updated | "B published *Fix timeout* into v1.1.0 (drafted by A)", no diff |
| Direct save by an approver (no draft) | the existing `SAVE` row, `content_change_draft` null | the **new** version | "B saved v1.2.0", with the diff, exactly as today |
| Delete a draft | `DRAFT_DISCARD` | copied-from version | "A discarded *Fix timeout*" |

**Which payload an event belongs to**, so that the History tab finds it:

| `draft_origin` | `content_change_content_id` | Where the events show |
|---|---|---|
| `NEW_VERSION` | the identity being edited | That payload's History tab, from the first event |
| `NEW`, `DUPLICATE`, `CUSTOMIZE`, `IMPORT` | none until publish: the draft has no identity yet | On the draft itself before publish; on the **new** payload's History tab once published |

`content_changes` columns are `updatable = false`, so the rows of a new-payload draft are **not re-keyed** at publish.
Instead, the payload history query reads both: rows whose content id is the identity, **and** rows whose
`content_change_draft` is a draft of that identity (`draft_identity` is filled at publish). The whole story of the
draft, from creation to publish, then appears on the payload it became.

- A draft discarded before ever being published, for a payload that does not exist, has a history only on the draft
  row; once deleted, its rows remain in `content_changes` with the name kept (decision 15).
- `DUPLICATE` / `CUSTOMIZE` drafts: the source payload's History tab does **not** list them; the copy's
  history shows "created from v1.1.0 of *Source*" through `draft_copied_from` (decision 16).
- The prototype recorded `DRAFT_CREATE` and `DRAFT_DISCARD` in its own `content_history` table, and an UPDATE with
  `draft: true` on publish; this design covers the same events on `main`'s `content_changes`, plus the review ones.
- The `PayloadHistoryEntry` output gains the draft id, the draft name and the comment; the History tab filters by
  "versions" / "drafts" / "all".

### 4.9 Rebase a draft onto another version

**Need**: a draft is written against one version; meanwhile other versions are published (decisions 2, 11, 12), or
the user wants to start again from another one. A rebase **moves the draft onto another version** of the same payload:
what the draft changed stays, what the other version changed comes in, and every field both changed differently is a
**conflict the user settles** (decision 20).

**Which versions a draft can be rebased onto**:

| `draft_origin` | Base (`draft_copied_from`) | Possible targets |
|---|---|---|
| `NEW_VERSION` | the version being edited | any other version of the same identity, newest by default (also an older one) |
| `DUPLICATE` | the duplicated version | any other version of the duplicated payload |
| `CUSTOMIZE` | the Filigran version | any other non-revoked Filigran version of that catalogue payload: the same merge as updating a customized copy today |
| `NEW`, `IMPORT` | none | **None** (decision 20): with no common base there is nothing to rebase, and no two-way comparison is offered (the fallback below is only for a deleted base). The rebase routes refuse these drafts with `400`, the UI hides the action, and the user copies fields by hand |

A target that is revoked is refused for `CUSTOMIZE` (as `customize` does) and shown with a warning otherwise. When
the base version of a `NEW_VERSION`, `DUPLICATE` or `CUSTOMIZE` draft was deleted (`draft_copied_from` null), the
rebase falls back to a two-way comparison: every field
that differs between the draft and the target is a conflict.

```mermaid
sequenceDiagram
  actor U as Author or approver
  participant API as ThreatArsenalDraftApi
  participant RS as PayloadDraftRebaseService
  participant M as PayloadDraftMerge

  U->>API: GET …/drafts/{draftId}/rebase?target=v1.2.0
  API->>RS: preview(tenant, draft, target)
  RS->>M: compare(base = copied_from, target, mine = candidate from the draft)
  M-->>RS: fields: TAKE_APPLIED / KEEP_MINE / CONFLICT, per block
  RS-->>U: preview (nothing written) + draft_updated_at
  U->>API: POST …/drafts/{draftId}/rebase {target, choices, edits, draft_updated_at}
  API->>RS: apply(...)
  RS->>RS: 409 if draft_updated_at changed, else recompute, 400 if a conflict has no choice
  RS->>RS: rewrite the draft content and child rows,<br/>copied_from / version / hash := target
  RS->>RS: content_changes DRAFT_REBASE (old base in the comment)
  RS-->>U: the rebased draft
```

**How the merge works**, generalizing `PayloadCustomizationMerge` from its 7 customizable fields to the whole draft:

- **Compared content**: every `@Hashed` key of the canonical tree (`PayloadChangeKind.since`, files compared by
  document id, child objects such as output parsers and detection remediations compared as whole values), plus the
  `@NotHashed` content fields the draft mirrors (description, …), compared directly. Draft state (`draft_name`,
  status, author) is never merged.
- **Per field**: changed only by the target → `TAKE_APPLIED`; changed only by the draft → `KEEP_MINE`; changed by
  both to the same value → taken, no conflict; changed by both to different values → `CONFLICT`.
- **Blocks**: fields that only make sense together are settled together, as `CustomizableBlock` does
  (`EXECUTION`, `PLATFORMS`): a conflict on one field of a block takes the whole block from one side. The draft
  merge extends the blocks to every payload type (command executor + content, cleanup executor + command, platforms
  + architecture, arguments, prerequisites, output parsers, detection remediations, file, each type-specific group).
- **Choices**: `MergeChoice` as today: `KEEP_MINE`, `TAKE_APPLIED`, or `EDIT` with a value typed by the user, where
  the field is editable. A missing choice on a conflict refuses the apply (`MergeChoice.MISSING`).
- **Result**: the draft keeps its id, name, author, status and history; its content is rewritten and its three base
  columns move to the target. The merged content is validated like any draft save (decision 8). The draft is then
  up to date: publish's stale check passes if the target is still the newest.
- **Concurrency**: the apply carries the `draft_updated_at` read with the preview and recomputes the merge; a draft
  edited, or a target changed in place, in between gives `409` and a new preview. The publish lock is not needed:
  a rebase writes no version.
- **Shared code**: `PayloadCustomizationMerge` and the draft merge use one three-way engine (fields, blocks,
  statuses, choices), so that the customized-copy update and the draft rebase cannot drift. In option E, "mine" is a
  candidate `Payload` built from the draft, never persisted (same as the bump preview, §8).

---

## 5. Enforcement

With option E there is **nothing new to enforce at run time**: a draft has no `payloads` row and no contract, so
the executor, the launch checks and the implant fetch never see one. The gates are all at **write** time: every
path that creates or changes a version requires `APPROVE` or goes through a draft (§6).

Two guards to add as tests:

- an architecture test that every public method writing a `payloads` row through `PayloadLocalVersioning`,
  `PayloadCreationService` or `PayloadUpsertService` is reached only from an endpoint carrying `APPROVE` (or a
  system path listed in §6). The legacy `/api/payloads` routes are listed in it as an allowed exception, so the
  test names the bypass and fails when a new path is added;
- the mirror sync test (§3, recommendation): every content field of `Payload` and its subclasses, and of its child
  entities, has a counterpart on the draft model and in `PayloadDraftMapper`.

---

## 6. Write paths to gate

| Path | Today | With drafts |
|---|---|---|
| Threat Arsenal create / update | `CREATE` / `WRITE` publish | With `APPROVE`: publishes, as today (decision 1). Without: the UI saves a draft (`NEW` / `NEW_VERSION`) |
| Threat Arsenal duplicate | `DUPLICATE` publishes a new identity | With `APPROVE`: publishes, as today. Without: a draft with `draft_origin = DUPLICATE`, `draft_copied_from` = the duplicated version |
| Legacy `/api/payloads` create, update, duplicate, upsert | publish | **Unchanged for now**: still publish with the legacy capabilities, no `APPROVE` (decision 5; known bypass) |
| Customize a catalogue payload | `MANAGE` publishes a new identity `1.0.0` | With `APPROVE`: publishes, as today. Without: a draft with `draft_origin = CUSTOMIZE`, `draft_copied_from` = the Filigran version; publish calls `customize` (decision 9) |
| Update a copy's base (3-way merge) | publishes a new version | With `APPROVE`: publishes, as today. Without: the merge result becomes a `NEW_VERSION` draft of the copy |
| Threat Arsenal import (`ThreatArsenalApiImporter`) | `WRITE` publishes a new identity | With `APPROVE`: unchanged, publishes. Without: the payload becomes a draft with `draft_origin = IMPORT` (decision 7), and the response is the draft instead of the action |
| Scenario import with embedded payloads (`V1_DataImporter`) | publishes a payload when no installed version matches (`PayloadVersionMatcher`, same-content lookup) | A matched version is reused as today: nothing is published, no right needed. An unmatched payload: published with `APPROVE`; without it, the **whole import is refused** (decision 18): nothing is written, and the error names the payloads that are not published. Once they are published, importing the same file again matches them by content |
| Catalogue install | `MANAGE` installs a Filigran version | Trusted release, no draft (tech-design §9, question 1) |
| Collector upsert | service account publishes | Trusted, no draft (tech-design §9, question 4) |
| Starter-pack processors, migrations | system | Unchanged |

---

## 7. Decisions

| # | Question | Decision |
|---|---|---|
| 0 | Mirror in Java: **independent copy** + sync test, or a **shared `@MappedSuperclass`** with `Payload`? | **Independent copy.** `PayloadDraft` and its subclasses (`CommandDraft`…) are their own classes; `Payload` is not refactored. Drift is caught by the reflection sync test on the Java side (§5) and by review on the SQL side (decision 13) |
| 1 | May an approver publish **their own** draft? | **Yes**, recorded as a self-approval (`author = reviewer`). An approver may also **save a version directly, with no draft**: the save path of `main`, recorded by its `SAVE` row only. A later tenant setting could require a second approver |
| 2 | Several drafts at once on the same payload? | **Yes**, by any number of users, with no lock. Each has its own name (duplicates allowed, decision 17). The first one published wins; publishing another `NEW_VERSION` draft copied from an older version is then refused as stale (§4.3) and its author rebases it (§4.9) |
| 3 | Is the version's author the drafter or the publisher? | **The drafter.** `payload_author_user` = `draft_author`, also when an approver edited the draft in review. The publisher is `draft_reviewer` on the draft and the user of the `SAVE` history row. For a direct save (decision 1), author and publisher are the same person, as today |
| 4 | Who sees others' drafts? | **Everyone.** Anyone who can read the payload sees all its drafts, whoever wrote them; drafts of new payloads are visible to anyone with `ACCESS_THREAT_ARSENALS`. Editing stays with the author and the approvers. A draft never runs, so showing it exposes nothing that runs, and authors see each other's work before starting a duplicate fix |
| 5 | Do the deprecated `/api/payloads` routes (client-python) require `APPROVE`? | **No, kept as they are for now.** They publish directly with the legacy capabilities: a known bypass of the review, listed as an exception in the architecture test (§5). Revisit when the routes are removed, or if a tenant enforces maker-checker strictly |
| 6 | Can an author **test-run** a draft on an agent before review? | **No.** No draft may run, in any form: no test run, no ephemeral or unlisted version. Content runs only once published. An author who needs to try it asks an approver to publish it, then fixes it with a new version |
| 7 | Import: drafts or direct publish? | **It depends on the user's rights.** With `APPROVE` the import publishes, as today. Without it, a Threat Arsenal import turns the payload into a draft (`draft_origin = IMPORT`) that goes through review like any other; a scenario import is refused instead (decision 18). Payloads matched to an installed version are reused and need no draft (§6) |
| 8 | Validate a draft fully at **save** or only at **submit**? | **At save.** Every save runs the validation of a direct save, so a draft is always complete and publishable as far as content goes. The draft tables keep the `NOT NULL` constraints of `payloads`, which makes the two schemas identical on content columns and the mapper simpler. Cost: no saving a half-filled form |
| 9 | Customized copies: does publishing a copy's draft need the Filigran base to be non-revoked? | **Same rule as `customize` today.** Publishing a `CUSTOMIZE` draft calls `customize`, so it is refused when the Filigran base is revoked, with the same error; the draft stays as it is and can be published once the revocation is lifted. No separate check on drafts |
| 10 | What happens to open drafts when the payload is deleted or uninstalled? | **Deleted with the identity, after a confirmation in the UI.** Every draft of the identity, whatever its status, goes with it (`draft_identity` FK `ON DELETE CASCADE`). The delete dialog counts them first and asks the user to confirm (§4.6); the API does not need a flag, the dialog is the safeguard. The `content_changes` rows stay, their draft link set to null, with the draft name kept. Drafts that only **copied** from this payload (`DUPLICATE`, `CUSTOMIZE`, other identities) are not deleted: their `draft_copied_from` becomes null and they show "Copied from vX, deleted". A catalogue payload has no drafts of its own (catalogue versions are not edited), so uninstalling one deletes none |
| 11 | Can several new drafts be started from the **same rejected draft**? | **Yes.** Two people may try two fixes; each is its own draft with `draft_rejected_from` set to the same rejected draft. No limit and no lock. The first one published wins; the next is refused as stale (§4.3) and can be rebased (§4.9). That stale check exists only for `NEW_VERSION` drafts: for a draft with no identity yet (`NEW`, `DUPLICATE`, `CUSTOMIZE`, `IMPORT`), two drafts from the same rejected one would publish as **two separate payloads**, so the review screen lists the other drafts sharing its `draft_rejected_from` for the approver to see. The prototype allowed only one rework per rejected version |
| 12 | Does a new draft from a rejected one keep the **rejected draft's base**, or move to the newest version? | **Keep the rejected draft's base.** The new draft copies `draft_copied_from` (and its version and content hash) from the rejected draft, because its content was written against that version. If a newer version appeared meanwhile, publish refuses it as stale (§4.3) and the author rebases it (§4.9), or rebases it beforehand |
| 13 | Is the "same migration changes both tables" rule enforced by a tool, or by review? | **By review.** No schema test. For the review to catch it, the rule goes in `.github/instructions/migration.instructions.md` (read by the automatic Copilot review and the Migration Reviewer): a migration that changes a content column of `payloads` or of its child tables changes the same column on `payload_drafts` and its child tables in the same file. The Java sync test (§3) still covers the entities and the mapper, not the SQL |
| 14 | Record every **edit** of a draft in the history? | **No.** Edits are not recorded in `content_changes`, and there is no `DRAFT_SAVE` action. The draft row keeps last edited by / at; the history records lifecycle steps only. What a published version changed is still shown, as today, by the diff of its `SAVE` row |
| 15 | Keep history rows of a discarded draft of a payload that never existed? | **Keep them.** `content_changes` rows are never deleted: the rows of a discarded draft stay, their draft link set to null, with the draft name kept, as an audit trail. Nothing shows them today; a tenant-level "drafts" history view could, later |
| 16 | Show `DUPLICATE` / `CUSTOMIZE` drafts in the **source** payload's history too? | **No.** The source payload's History tab lists only its own versions and drafts. The copy shows where it came from ("created from v1.1.0 of *Source*", through `draft_copied_from`), so the link is kept on the copy's side only |
| 17 | Draft name unique among open drafts, among all drafts of the payload (as the prototype did), or not at all? | **Not checked.** Names may repeat; drafts are told apart by id, status, author, date and copied-from version, and the history quotes the name at the time of each event |
| 18 | Scenario import without `APPROVE`, with payloads not installed: what do their injects point to? | **Raise an error.** An inject cannot point to a draft, and a scenario imported with injects missing their payload would look complete but not run as written. The import stays all-or-nothing: it is refused, nothing is written, and the error lists the payloads to publish first ("ask a user with the *Approve content* right to import it, or have these payloads approved, then import again"). Re-importing then reuses the published versions through `PayloadVersionMatcher`. Later, maybe: an "import these payloads as drafts" action from that error, in its own transaction |
| 19 | Keep a draft row once it is approved and published, or delete it? | **Keep it** as the review record. Its content is never read again (the version holds the same content), but the row carries what the version does not: the link from the history of a draft of a new payload (`NEW`, `DUPLICATE`, `CUSTOMIZE`, `IMPORT`) to the payload it became (`draft_identity`, filled at publish), the chain of rejected drafts (`draft_rejected_from`), and the review data (author, reviewer, submitted / reviewed at, "published from draft *X*"). Cost: one unread copy of each reviewed version's content, small next to the rejected drafts already kept. Deleting it would need a plain draft id in the history, a history query going through the version's `SAVE` rows, and the rejection chain stored on history rows. It cannot be emptied instead, its content columns being `NOT NULL` (decision 8) |
| 20 | How does a draft catch up with a version published after its base, or move to another version? | **A rebase with conflict resolution, in every option** (§3, §4.9). A three-way merge (base = the version the draft was copied from, target = the version chosen, mine = the draft) on the engine of `PayloadCustomizationMerge`, shared with it. Fields changed on one side are merged on their own; fields both changed differently are conflicts settled per block with `MergeChoice` (mine, theirs, edit). The draft keeps its identity and history, its base moves to the target, and a `DRAFT_REBASE` event is recorded. `NEW` / `IMPORT` drafts are **excluded**: they have no base, and no two-way comparison is offered instead |

---

## 8. Spike checklist (to validate in code)

- [ ] Round-trip: copy a version into a draft, map it back to `PayloadUpdateInput`, publish it through
      `PayloadUpdateService.updatePayload` → same content hash as a direct save of the same content.
- [ ] Bump preview: `PayloadChangeKind.of(copiedFrom, candidateFromDraft, attackPatterns)` without persisting the
      candidate (check `generateDuplicatedPayload` does not flush).
- [ ] Mirror sync test: reflection over `Payload`, its 6 subclasses and child entities against the draft model.
- [ ] Same constraints: the content columns of `payload_drafts` and its child tables carry the same `NOT NULL` and
      checks as `payloads`, and the draft save runs the same validation as a direct save (one shared validator, not a
      copy, extracted from `ThreatArsenalService`; add the `@Valid` missing today on `arguments` / `prerequisites`,
      reuse-api-ui.md §2).
- [ ] Files: an executable / file-drop draft holds an FK to a `Document`; check no orphan cleanup removes a document
      only a draft references.
- [ ] `APPROVE` as a capability-only action: `AccessControlAspect` with `Action.APPROVE` and no `resourceId`, like
      `REVOKE`; a role with `APPROVE_` and without `MANAGE_` can review but not draft or save directly.
- [ ] Stale detection under concurrency: two publishes on the same identity (lock in `addVersion` already exists).
- [ ] History: payload history query = rows by content id ∪ rows linked to a draft of the identity, paginated and
      sorted by date in one query (no merge in Java); check the existing `(tenant, type, content id)` index still
      serves it.
- [ ] Migration on `content_changes`: `content_change_draft`, `content_change_draft_name`, `content_change_comment`,
      `content_change_version` nullable.
- [ ] Migration: `payload_drafts` and its 4 child tables + 3 join tables (tenant table skill), capability backfill for
      roles with `MANAGE_` or `DELETE_THREAT_ARSENALS`.
- [ ] Scenario import without `APPROVE`: refused with the list of unpublished payloads, nothing written; after those
      payloads are published (an `IMPORT` draft not edited in review keeps the file's content hash), the same file
      imports and its injects get the published versions through `PayloadVersionMatcher`.
- [ ] Rebase: extract the three-way engine from `PayloadCustomizationMerge` (fields, blocks, statuses, choices) and
      run it on a draft candidate; check the canonical tree covers child objects and files well enough to merge them
      as whole values, and that the customized-copy update still passes its tests on the shared engine.
- [ ] Rebase then publish: a draft rebased onto the newest version publishes without `409`, with the bump computed
      against that version.
- [ ] Notifications: a draft save sends no `CREATE` / `UPDATE` on `PAYLOAD` (`NotificationResourceCatalog.fromEntity`
      finds no entry for `PayloadDraft`); each `DRAFT_*` event reaches the triggers §4.7 lists for its origin, after
      commit only. A non-admin recipient holding only `ACCESS_THREAT_ARSENALS` receives a `PAYLOAD` event, the draft
      id of a `NEW` draft included (fails today if §4.7's blocker on `main` is real).
