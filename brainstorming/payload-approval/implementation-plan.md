# Payload Approval: Implementation Plan

> [!WARNING]
> **Details option E only** of the [draft spike](./draft-entity-spike.md): drafts in their own typed tables. Option A
> (tech design §10) would need another plan: no draft tables or mirror, but a filter on drafts in every reader of
> `payloads`.

**Status**: draft, to review with the team. It splits [tech-design.md](./tech-design.md) §2 onward into tasks,
**one reviewable PR each**, grouped by user story. The `split-tasks` skill reads it to create
the issues under epic [#9797](https://github.com/OpenAEV-Platform/openaev/issues/9797).

**Feature flag**: `PAYLOAD_APPROVAL` (`PreviewFeature`), from US1.3 to the last story. It hides the draft routes
and UI, and keeps the "`APPROVE` required" gate of the existing write paths off (tech design §5), so every task can
merge on `main` on its own. US0 and the prerequisites ship without it: they change nothing for users.

**Every task**:

- checks first that its issue is free and that no open PR covers it (AGENTS.md, *Before Starting a Task*);
- carries its own tests (`testing.instructions.md`);
- creates tenant tables through the `add-tenant-table` skill and migrations through `add-migration`;
- when it adds a migration (US1.1, US5.1), runs the `review-migration` skill or the Migration Reviewer agent before
  its PR leaves draft.

---

## Prerequisites (refactors on `main`, no flag)

Each one stands alone, changes no behaviour, and unblocks a later story. All three can start on day one.

| Task | Title | Delivers | Depends on |
|---|---|---|---|
| P1 | Extract the Threat Arsenal action validator | `ThreatArsenalActionValidator`, public, called by the direct create and update. It holds the checks private to `ThreatArsenalService.updateActionPayloadBased` today (architecture, expectations, documents), plus the missing `@Valid` on `arguments` / `prerequisites` | — |
| P2 | Extract the three-way payload merge engine | `PayloadMergeEngine` (fields over the canonical tree, blocks, `MergeStatus`, `MergeChoice` with `EDIT`), used by `PayloadCustomizationMerge` with its current 7 fields. The customized-copy update keeps its tests green | — |
| P3 | Fix the recipient check of payload notifications | `PAYLOAD` events checked on the threat arsenal right instead of the deprecated `ACCESS_PAYLOADS`, so non-admin subscribers receive them. Starts with the failing test (tech design §7) | — |

## US0 — "Approve content" permission

Issue [#9798](https://github.com/OpenAEV-Platform/openaev/issues/9798), already written: a single task.

| Task | Title | Delivers | Depends on |
|---|---|---|---|
| US0 | "Approve content" permission and migration of existing roles | `Action.APPROVE`, `APPROVE_THREAT_ARSENALS` under `ACCESS_`, in the default *Manager* role, `BYPASS` covering it; migration giving it to every tenant role holding `MANAGE_` or `DELETE_`; frontend role form and CASL action; a *Junior* role in the dev data | — |

## US1 — An author saves drafts

*As an author, I save my changes to a payload as a named draft that nothing can run, edit and rename it, and delete
it, without publishing anything.*

| Task | Title | Delivers | Depends on |
|---|---|---|---|
| US1.1 | Draft model and tables | `PayloadDraft` and its 6 subclasses, 4 child entities, 3 join tables; one migration creating the 8 tenant tables; repository; two-tenant isolation test; **mirror sync test** (reflection over `Payload`, subclasses, children); the "same migration changes both tables" rule added to `migration.instructions.md` | — |
| US1.2 | Draft mapper and transient payload | `PayloadDraftMapper`: version → draft, draft → `ThreatArsenalActionUpdateInput` / create input, draft → unsaved `Payload` through `PayloadCreationService.toPayload`. Round-trip test: a version copied to a draft and mapped back gives the same content hash. Sync test extended to the mapper | US1.1, P1 |
| US1.3 | Draft API: create, read, edit, rename, delete | Flag `PAYLOAD_APPROVAL`; `ThreatArsenalDraftApi` and `PayloadDraftService` for `NEW` and `NEW_VERSION` drafts: create, get, list per action, search, edit (full validation), rename, delete an open draft; `changes` endpoint (diff and bump against the base); `PayloadDraftOutput` | US1.2 |
| US1.4 | Draft editing in the Threat Arsenal | `submitActions` slot in `ThreatArsenalActionForm`; **Save draft**; **Drafts** tab in the action drawer (name, status chip, copied from, author, date, edit, rename, delete); "New draft" menu entry; draft count in the payload delete dialog (from the drafts of the action); frontend flag check; API calls and regenerated types | US1.3 |

## US2 — An approver reviews and publishes

*As an author, I submit my draft for review. As an approver, I see what it changes, then publish it or reject it
with a reason; I may also publish my own draft or save directly.*

| Task | Title | Delivers | Depends on |
|---|---|---|---|
| US2.1 | Review and publish API | Submit, withdraw, reject (comment), redraft from a rejected draft, publish: identity lock, `409 DRAFT_STALE`, mapping to the existing update / create, author = drafter, reviewer recorded, self-approval. `APPROVE` checks on every review route | US0, US1.3 |
| US2.2 | `APPROVE` required on direct writes | With the flag on, Threat Arsenal create, update, duplicate require `APPROVE` as well. Architecture test listing every version-writing path, the legacy `/api/payloads` routes as the named exception | US0, US2.1 |
| US2.3 | Review in the Threat Arsenal | **Submit for review**, **Withdraw**, **Publish** buttons by right; review screen (diff with `VersionChanges`, bump, Approve and publish, Reject with a reason); the stale error names the newest version (its rebase action comes with US3.2); **New draft from this one** on a rejected draft | US1.4, US2.1 |
| US2.4 | Review queue | "Has a draft" on cards and rows; "Waiting for review" facet and counter; list of drafts of new payloads (they have no card), opening the review screen | US2.3 |

## US3 — A draft catches up with another version

*As an author or approver, I move a draft onto a newer (or another) version, keep my changes, take the other
version's changes, and settle each conflict.*

| Task | Title | Delivers | Depends on |
|---|---|---|---|
| US3.1 | Rebase API | `PayloadDraftRebaseService` on `PayloadMergeEngine` extended to every draft field and block; preview and apply routes; `409` on a concurrent change, `400` on an unsettled conflict or a `NEW` / `IMPORT` draft; two-way fallback when the base was deleted | P2, US1.3 |
| US3.2 | Rebase dialog | `PayloadUpdateTarget` after `ScenarioUpdateTarget`, with two instances (customized copy update, draft rebase); **Edit** choice; labels of every field; entry on open drafts and on `409 DRAFT_STALE` | US3.1, US2.3 |

## US4 — Copies and imports go through drafts

*As an author without the right to approve, duplicating, customizing, updating a copy's base or importing gives me
a draft to submit, never a published version.*

| Task | Title | Delivers | Depends on |
|---|---|---|---|
| US4.1 | Duplicate, customize and copy update as drafts | Without `APPROVE` (flag on): `DUPLICATE` and `CUSTOMIZE` drafts, publish through `customize` (refused while the base is revoked); the merge result of a copy's base update becomes a `NEW_VERSION` draft. Frontend: the menu entries and the update dialog lead to the draft | US2.2 |
| US4.2 | Imports without the right to approve | Threat Arsenal import gives an `IMPORT` draft; scenario import refused as a whole when a payload is unmatched, listing them; re-import after publish matches them by content | US2.2 |

## US5 — History of drafts

*As a reader of a payload, its History tab tells what happened to its drafts, and which draft each version came
from.*

| Task | Title | Delivers | Depends on |
|---|---|---|---|
| US5.1 | Draft events in the history | Migration on `content_changes` (draft FK, draft name, comment, nullable version); the 9 `DRAFT_*` actions written at each transition; `SAVE` row linked to its draft at publish, `DRAFT_PUBLISH` when the publish updates a version in place; payload history query reading rows by identity and by draft, in one paginated query; outputs extended | US2.1 |
| US5.2 | Drafts in the History tab | Labels of the `DRAFT_*` actions, rows with no version, "versions / drafts / all" filter, "published from draft *X* (drafted by A)" | US5.1 |

## US6 — Notifications on drafts

*As an approver, I subscribe to submitted drafts; as an author, to the outcome of mine.*

| Task | Title | Delivers | Depends on |
|---|---|---|---|
| US6 | Draft events on payload triggers | The 5 `DRAFT_*` event types on `PAYLOAD`; `PayloadDraftNotificationListener` through `ContentNotifier`, the id per origin, messages naming the draft; frontend labels, colours and links opening the draft | P3, US2.1 |

## Release

| Task | Title | Delivers | Depends on |
|---|---|---|---|
| R1 | Remove the `PAYLOAD_APPROVAL` flag | Flag removed back and front; user documentation of the review flow | Every story above |

---

## Parallel work

```mermaid
flowchart LR
  P1[P1 validator] --> US12
  P2[P2 merge engine] --> US31
  P3[P3 notification recipients] --> US6
  US0[US0 APPROVE capability] --> US21
  US11[US1.1 model] --> US12[US1.2 mapper]
  US12 --> US13[US1.3 draft API]
  US13 --> US14[US1.4 draft UI]
  US13 --> US21[US2.1 review API]
  US13 --> US31[US3.1 rebase API]
  US21 --> US22[US2.2 APPROVE on writes]
  US21 --> US23[US2.3 review UI]
  US14 --> US23
  US23 --> US24[US2.4 review queue]
  US31 --> US32[US3.2 rebase dialog]
  US23 --> US32
  US22 --> US41[US4.1 copies as drafts]
  US22 --> US42[US4.2 imports]
  US21 --> US51[US5.1 history]
  US51 --> US52[US5.2 history tab]
  US21 --> US6[US6 notifications]
```

- **Day one**, five people can start at once: P1, P2, P3, US0 and US1.1. None depends on another.
- **The critical path** is the backend chain US1.1 → US1.2 → US1.3 → US2.1: it unlocks every other story. Keep its
  reviews fast.
- **Once US1.3 is merged**, the draft UI (US1.4), the review API (US2.1) and the rebase API (US3.1) run in parallel.
- **Once US2.1 is merged**, history (US5.1), notifications (US6), the write gate (US2.2) and the review UI (US2.3)
  run in parallel.
- **Smallest usable slice**: US0, US1, US2.1 to US2.3. An author drafts and submits, an approver publishes. Rebase,
  copies, imports, history and notifications follow behind the same flag.

## Risks

| Risk | Where | Mitigation |
|---|---|---|
| The two models drift apart | Every later change to `payloads` | Mirror sync test (US1.1, US1.2), migration rule in review |
| The transient `Payload` flushes or triggers listeners | US1.2, US1.3 (bump preview) | Round-trip test and a check that `toPayload` and `PayloadChangeKind` persist nothing |
| A document referenced only by a draft is cleaned up | US1.1 | Check the orphan-document cleanup counts the draft FKs |
| History query too slow once it reads by draft | US5.1 | One query, existing `(tenant, type, content id)` index checked with `EXPLAIN` |
| A write path to `payloads` is missed by the gate | US2.2, US4 | The architecture test fails on any new path not listed |
