# Payload Approval: Implementation Plan

**Status**: draft, phased build of [tech-design.md](./tech-design.md) §2 onward (option A: a draft is a
`payloads` row with a lifecycle status). Two plans are proposed, to choose between:

- **Plan 1, by layer** (below): schema, then services, then enforcement, then API, then UI. Fewer PRs, each one
  coherent for a backend reviewer, but **nothing is visible in the UI before Task 7**.
- **[Plan 2, by vertical slice](#alternative-plan-2-vertical-slices-each-one-testable-in-the-ui)**: every task
  ships backend *and* frontend and ends on something the product team can click. More PRs, more frontend
  context-switching, but every task ends on something clickable and the riskiest property (a draft cannot run)
  is proved early rather than asserted.

Each task in either plan is sized for one reviewable PR; a task is not started before the ones it depends on are
merged. `payload_based_on` (the active link from a draft to the version it was created from, tech-design.md §3)
ships with the first task that creates a draft and is read from then on.

**Not planned here**: the three product questions logged in tech-design.md §9 (A1–A3) are open; Task 2
(`PayloadApprovalService`) takes the conservative answer for each (no draft from a `NOT_APPROVED` payload other
than a redraft of that exact row; a duplicate of an `APPROVED` payload starts `DRAFT`, like every other create
path) until product answers, and is adjusted in a follow-up task if the answer differs.

| # | Task | Sizing  | Depends on | Touches | Done when |
|---|---|---|---|---|---|
| 0 | Capability `APPROVE_THREAT_ARSENALS` | S  | — | `Capability`, `ResourceType` (unchanged), migration granting `APPROVE_` to every role holding `MANAGE_` or `DELETE_THREAT_ARSENALS` | Migration idempotent, re-runnable; no behaviour change: every current writer already holds `APPROVE_` |
| 1 | Schema: status, approval columns, the active link, the partial index | S | 0 | Flyway migration on `payloads` (`payload_status` new values, `payload_approved_by`, `payload_approved_at`, `payload_rejection_reason`, `payload_based_on`), on `payload_identities` (`latest_approved_payload_id`), the partial unique index, `content_changes.content_change_payload_id` | Existing rows backfilled `APPROVED` (`payload_approved_by` = a system marker, `payload_approved_at` = `payload_created_at`), `latest_approved_payload_id` backfilled from `latest_version`; migration follows ADR-023 if `payloads` is classed a growing table (`data-migration-table-sizes.txt`) |
| 2 | `PayloadApprovalService`: publish, approve, reject, discard, redraft | L   | 1 | New service, `PayloadChangeGuard` (`DRAFT` rows become editable in place, non-`DRAFT` local rows refused), `PayloadLocalVersioning.addVersion` and `PayloadLatestVersionListener` (exclude `DRAFT` from "highest"/`latest_version`, maintain `latest_approved_payload_id`) | Unit + integration tests for every transition in tech-design.md §4; a direct save by an `APPROVE`+`MANAGE_` user still goes straight to `APPROVED`, unchanged behaviour |
| 3 | Enforcement at every reader | M | 2 | `InjectorContractSpecification.withLatestInstalledPayload` (reads `latest_approved_payload_id`), `PayloadVersionService.versions()` / `refuseUnlessOtherVersion` (new `VERSION_NOT_APPROVED`), launch check / executor / implant fetch (new `PayloadApprovalService.refusal`, mirroring `PayloadRevocationService`), Threat Arsenal search and catalogue matching | Architecture test from tech-design.md §5 green: every write path to `payloads` is reached only from an `APPROVE`-gated or system entrypoint, or produces a `DRAFT` row; a manual check confirms a `PENDING_APPROVAL` or `NOT_APPROVED` version cannot be launched, executed, or fetched by an implant |
| 4 | API routes | S | 3 | New endpoints (`publish`, `approve`, `reject`, `redraft`) under the existing tenant Threat Arsenal API; `APPROVE` added to existing create/update/duplicate/customize/import endpoints, gated by `PAYLOAD_APPROVAL` (off); search gains a `payload_status` facet | OpenAPI/Swagger documents the new routes; existing routes behave exactly as before while the flag is off |
| 5 | Rebase: shared three-way merge | MS? | 2 | Extract `PayloadMergeEngine` from `PayloadCustomizationMerge`; `PayloadDraftRebaseService` (preview / apply) reading `payload_based_on`; `409 DRAFT_STALE` at publish when the base has moved | Customize-update's existing tests still pass against the extracted engine (no behaviour change there); a new draft rebased onto a newer version keeps the fields only the draft changed |
| 6 | History and notifications | M  | 2, 3 | New `ContentChange.Action` values (`DRAFT_SAVE`, `APPROVE`, `REJECT`, `DRAFT_REBASE`, `DRAFT_DISCARD`); the `ACCESS_PAYLOADS` recipient-check fix (tech-design.md §7) so `PAYLOAD` notifications reach more than admins/`BYPASS`; `DRAFT_SUBMITTED` / `DRAFT_REJECTED` / `DRAFT_PUBLISHED` events | A draft's every save shows in the History tab (the user's own requirement); a reject reaches the author by notification |
| 7 | Frontend | M  | 4, 5, 6 | Status chip (four new values), **Save draft** / **Publish** / **Approve** / **Reject** actions on the action form and drawer, Versions tab filtering, History tab "versions / drafts / all" filter, delete-payload dialog copy, rebase dialog, CASL gating on `APPROVE` + `PAYLOAD_APPROVAL` | Manual pass of the golden path (author drafts, publishes, approver approves) and the reject → redraft path in a running instance; `yarn check-ts`, `yarn lint` clean |
| 8 | Flip readiness | S | 7 | Turn on `PAYLOAD_APPROVAL` in a test tenant; `docs/` page for maker-checker if one is warranted (`review-docs` skill) | A tenant admin can remove `APPROVE_` from an authoring role and see the flow gate correctly, with no regression on a role that keeps it |

**Sequencing note**: Tasks 2 and 3 are where the bulk of the risk sits (every reader of `payloads` that offers a
version to run, tech-design.md §5) — they should not be split further, since a partially-applied filter list is
worse than the current state. Tasks 5, 6 and 7 can run in parallel once 2 and 3 are merged.

---

## Alternative plan 2: vertical slices, each one testable in the UI

Same scope, cut the other way. Two things drive it:

1. **The product team clicks something after every task.** Each slice carries its own frontend, so the flow can
   be reviewed in a flagged tenant while it is being built, not after.
2. **The enforcement list ships first, as a no-op.** Plan 1's Task 3 (every reader that must skip a
   non-`APPROVED` row) is the scariest change, and Plan 1 merges it *after* drafts already exist. Here it lands
   in Task 1, when **every row is `APPROVED`** and every filter is therefore a no-op: the entire existing test
   suite must stay green with no test changed, which is a far stronger proof than reviewing a list of call
   sites. From Task 2 on, every draft created is safe by construction rather than by vigilance.

Everything stays behind `PAYLOAD_APPROVAL`, and **the gate itself ships last** (Task 8): until then every writer
still holds `APPROVE`, so no task before it can regress a tenant that is not testing the feature.

| # | Task | What product can test in the UI | What it changes | Why it is safe to merge |
|---|---|---|---|---|
| 0 | Capability `APPROVE_THREAT_ARSENALS` | *Approve content* appears in the role editor and can be ticked / unticked | `Capability`, the migration granting it to every role holding `MANAGE_` or `DELETE_THREAT_ARSENALS`, the CASL subject | Nothing reads the capability yet |
| 1 | Payload notifications reach their subscribers (prerequisite, **no dependency**) | As a non-admin whose role holds `ACCESS_THREAT_ARSENALS`, subscribe to a payload trigger and revoke a payload: the notification arrives. Today it does not | The recipient check of every `PAYLOAD` event reads the deprecated `ACCESS_PAYLOADS`, which no role has held since migration V5_09 — it reads the threat arsenal right instead, with a test pinning it (tech-design.md §7) | A fix to what is already broken on `main` for `REVOKED`, `REVOCATION_LIFTED`, `BASE_UPDATE_AVAILABLE` and `NEW_PAYLOAD_VERSION`, independent of approval: it can run in parallel with Tasks 0 and 2 from day one. It **widens** who receives payload notifications, so it belongs in the release note |
| 2 | Status on screen, enforcement as a no-op | Every existing payload shows **Approved**, everywhere. Pickers, version select, Versions tab, launch, atomic testing: **nothing else changed** | Schema: four new `payload_status` values, `latest_approved_payload_id`, both backfilled from the current state. Every reader of tech-design.md §5 switched over (`withLatestInstalledPayload`, `versions()`, `refuseUnlessOtherVersion`, numbering, `PayloadLatestVersionListener`, and `PayloadApprovalService.refusal` at the launch check, the executor and the implant fetch). Frontend: the status chip learns the four values | Every row is `APPROVED` and `latest_approved_payload_id` equals `latest_version`, so every filter added is a no-op. **The whole existing test suite stays green with no test modified** — that is the acceptance criterion |
| 3 | Save a draft (a draft is a dead end for now) | Create a payload or edit one with **Save draft**; edit the draft again and again; see it listed with a `DRAFT` chip; discard it. Then check it is **nowhere**: not in the inject picker, not in the version select, not in the Versions tab, not launchable, not fetchable by an implant | `payload_based_on`, the partial unique index, `DRAFT` creation on create / edit, `PayloadChangeGuard` (a `DRAFT` row is editable in place, as no version row is today), numbering and `latest_version` exclude `DRAFT`. Frontend: **Save draft**, the drafts list, discard | The invisibility this task relies on was already merged and proved in Task 2. No publish path exists yet, so a draft cannot become a version by any route |
| 4 | Publish, as a single user | Draft → **Publish** → it gets a real version number, appears in the picker, is selectable by an inject, and writes its `SAVE` row in the History tab | The publish transition (lock the identity, assign the number, `SAVE` row), going straight to `APPROVED` for an `APPROVE` holder (self-approval, decision 1); the publish endpoint. Frontend: **Publish** | The full loop now works for one user holding both rights, which is what every writer holds today — so it is today's behaviour plus an optional intermediate step |
| 5 | The two-person flow | User A (role without *Approve content*) drafts and publishes → **Waiting for review**; user B approves → it becomes runnable; or rejects with a reason → **Not approved**, and A sees why in the drawer | `PENDING_APPROVAL`, approve and reject transitions, `payload_approved_by` / `_at` / `payload_rejection_reason`, the approve and reject endpoints. Frontend: the review screen with the diff against `payload_based_on`, Approve / Reject, the "waiting for review" facet | A `PENDING_APPROVAL` or `NOT_APPROVED` row is filtered out by the readers merged in Task 2 — this is the first task where those filters stop being no-ops, and Task 3 already exercised them on `DRAFT` |
| 6 | Rework a rejection | On a **Not approved** version, **New draft from this one**: the copy carries its content and its original base, and can be published again | The redraft transition, `payload_based_on` copied from the rejected row's own base (decision 12), several redrafts allowed (decision 11). Frontend: the action on a `NOT_APPROVED` row | A redraft is an ordinary `DRAFT`, already covered by Tasks 3 and 5 |
| 7 | The history | The History tab shows every draft save, the publish, the approve and the reject with its comment, and filters versions / drafts / all | `content_change_payload_id`, the new `ContentChange.Action` values (`DRAFT_SAVE`, `APPROVE`, `REJECT`, `DRAFT_REBASE`, `DRAFT_DISCARD`) | Additive: existing `SAVE` rows and their diffs are untouched |
| 8 | Notify on every outcome | Subscribe to the payload trigger: A publishes → the approvers are told a draft is waiting; B rejects → A gets it with the comment, and the link opens the draft; B approves → A is told, with the new version number | `DRAFT_SUBMITTED`, `DRAFT_REJECTED`, `DRAFT_PUBLISHED` on the existing `PAYLOAD` trigger (tech-design.md §7), published in the transaction and sent after commit, like revocations. Frontend: the labels, colours and links of the `DRAFT_*` events | Additive events on a trigger nobody is subscribed to by default, on the recipient check fixed in Task 1. **After the history on purpose**: Task 7 settles which transitions are recorded and how they are named, so what is notified and what is logged cannot drift apart |
| 9 | Concurrent drafts and rebase | Two drafts of the same payload; publish one; the other is refused with "a newer version exists" and offers **Update from another version**, with a per-field merge | `409 DRAFT_STALE` at publish, `PayloadMergeEngine` extracted from `PayloadCustomizationMerge` and shared with the customized-copy update, the rebase preview / apply. Frontend: the rebase dialog | The extraction is behaviour-preserving for the existing customize-update path, which keeps its tests as the regression net |
| 10 | Turn the gate on | Remove *Approve content* from a role: that user can now only save drafts, on **every** path — create, edit, duplicate, customize, update a copy's base, import. An approver is unaffected | `APPROVE` required on the existing write paths, the remaining paths routed to drafts, `PAYLOAD_APPROVAL` enabled, the architecture test of tech-design.md §5 | Everything it gates was built and tested in Tasks 3–9 with the gate open; this task only changes **who** may publish |
| 11 | Follow-up: the product answers | Depends on A1–A4 (tech-design.md §9) | A4 in particular: a **Copy as draft** choice on duplicate, if product wants one | Each answer is a small change on a flow that already exists |

**Where plan 1's big tasks went**: its Task 3 (enforcement) is Task 2 here, merged early and as a no-op. Its
Task 2 (`PayloadApprovalService`) is split by transition across Tasks 3, 4, 5 and 6 — draft, publish, approve /
reject, redraft — each with the UI that drives it. Its Task 6 (history *and* notifications) becomes three: the
prerequisite fix in Task 1, the history rows in Task 7, the approval events in Task 8. Its Tasks 4 and 7 (API,
frontend) are dissolved into the slice that needs them, and its Task 8 becomes Task 10 here, unchanged in
spirit: the gate is the last thing to move.

**Cost of this plan**: more PRs (12 against 9), each touching both stacks, so a reviewer needs both hats or the
PR needs two reviewers; and the frontend is revisited seven times instead of built once, which means some
throwaway UI (the drafts list of Task 3 is extended in 5, 6 and 7). The gain is that every assumption in
tech-design.md is checked against a running platform within days rather than at the end.
