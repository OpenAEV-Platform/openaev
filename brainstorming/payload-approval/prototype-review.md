# Review of the approval prototype (`feature/approval-prototype`)

**Status**: spike notes, read-only review of the branch (draft PR
[#8366](https://github.com/OpenAEV-Platform/openaev/pull/8366), last commit `f4363b7deb` *name drafts and fold the
draft list*). Read with `git show` / `git diff main...`; nothing was checked out or changed.

**Why**: the spike in [draft-entity-spike.md](./draft-entity-spike.md) must say what to keep from the prototype.
The prototype's own notes are on the branch under `brainstorming/payload-approval/` (`BRIEF.md`, `PR-PLAN.md`,
`NOTION-task0..4.md`). They predate drafts and `main`'s versioning. The product behaviour is in
`docs/docs/usage/build/threat-arsenals/threat-arsenals.md` ("Approval of payloads", "Drafts").

---

## 1. The prototype in one picture

```mermaid
flowchart LR
  D["payload_drafts<br/>(JSON of the action form,<br/>shared, named)"] -->|Publish / Send for approval<br/>anyone with WRITE| V["payloads row = new version<br/>payload_approval_status"]
  V -->|author holds APPROVE| AP[APPROVED, automatic]
  V -->|author does not| PE[PENDING]
  PE -->|approve| AP
  PE -->|reject, reason| RJ[REJECTED]
  PE -->|newer version written| SU[SUPERSEDED]
  RJ -->|rework draft published<br/>row rewritten in place| PE
  AP -->|reject| RJ
  AP -->|reopen| PE
  RJ -->|reopen| PE
```

It is a **hybrid**: drafts are a separate table holding JSON (the spike's dropped option B), but the approval is on
the **version** (the spike's dropped option C). A draft is only a work area; "publish" always makes a numbered
version, and that version waits for approval.

## 2. What it implements

| Topic | Prototype |
|---|---|
| Draft storage | `payload_drafts`: identity (null = new action), source version and its number, optional `rework` (the rejected version it fixes), name (unique per identity, case ignored), content as TEXT JSON of the action update form, created/updated by |
| Approval storage | `payloads.payload_approval_status` (`PENDING`, `APPROVED`, `REJECTED`, `SUPERSEDED`; default `PENDING`, existing rows backfilled `APPROVED`), `payloads.payload_last_modified_by`, history table `payload_approvals` (status, origin, automatic, actor, comment), `payload_identities.latest_approved_payload_id` |
| Capability | `APPROVE_THREAT_ARSENALS`, **child of `ACCESS_`, sibling of `MANAGE_`** (an approver need not be an author). `Action.APPROVE`. Backfilled on every role holding `MANAGE_` or `DELETE_THREAT_ARSENALS`: maker-checker is opt-in by removing it |
| Who publishes | Anyone with `WRITE`. Button "Send for approval" without APPROVE, "Publish version" with it; the server decides the status |
| Auto-approval | Author holds APPROVE → `APPROVED` automatic. Trusted catalogue source (`openaev.payload-approval.trusted-sources`, default FILIGRAN) and system writes → `APPROVED`. Collectors follow the rights of their account |
| Four-eyes | **None**. `approve()` never compares the decider with the author |
| Submit / review state on drafts | **None**. Publishing is the submission; approvers never see drafts |
| Draft ownership | **None**. Drafts are shared with anyone having WRITE on the action; new-action drafts visible tenant-wide |
| Draft validation | Only at publish |
| Rework | Publishing a rework draft **rewrites the REJECTED row in place**, keeping its number, then sets it back to PENDING |
| Enforcement | `PayloadApprovalGate` (only APPROVED runs), read in `InjectService`, `AtomicTestingService`, chaining `InjectExecutionStep`, `Executor`, `ExecutableInjectService`; pickers use `withLatestApprovedPayload()` (inject contract API, AI orchestrator, inject assistant, security coverage). Scenario / simulation launch: a health-check warning, not a block; single atomic test: refused |
| Notifications | Live triggers only: `APPROVAL_PENDING`, `REJECTED` (payload), `PAYLOAD_PENDING_APPROVAL`, `PAYLOAD_REJECTED` (scenario). No draft events. Nobody is notified by default |
| UI | `ThreatArsenalDraftEditor` (draft selector, Save draft / Publish / Discard), "Drafts (n)" folded row in the Versions tab, `VersionApprovalPanel` (diff with the last approved version, Approve / Reject), status chips, pending/rejected tiles |

## 3. Why it cannot be merged as is

The prototype branched from `main` on 2026-10-07, before the payload versioning landed. It carries **its own,
earlier versioning model**, incompatible with `main`'s:

| | Prototype | `main` |
|---|---|---|
| Identity migration | `V6_20261027100700000__Payload_identities` | `V6_20261110090000000__Payload_identities` |
| Identity PK / FK on `payloads` | `identity_id` / `identity_id` | `payload_identity_id` / `payload_identity` |
| Latest pointer | `latest_payload_id` (string) | `latestVersion` relation |
| Versioning classes | `PayloadVersionService.addVersion`, `PayloadVersionNumbering` | `PayloadLocalVersioning`, `PayloadChangeKind` (`@Hashed(change = …)`), `PayloadChangeGuard` |
| When versioning applies | Always, collector payloads included | Local payloads, `CATALOG` preview on; collector payloads stay one row |
| History | `content_history` (branch-only) | `content_changes` |
| Jackson | `com.fasterxml.jackson` | Jackson 3 (Spring Boot 4) |

Every approval migration references the branch's columns. Reuse means **re-implementing on `main`'s model**, not
rebasing.

## 4. Conflict with the need of this spike

The need ([draft-entity-spike.md §1](./draft-entity-spike.md#1-the-need)): **user A cannot publish**. In the
prototype, A *can* publish: the result is a PENDING version, which:

- consumes a version number and gets its own injector contract;
- is visible in the Versions tab and the inject version select (with a chip), and must be filtered or refused in
  about ten places (`PayloadApprovalGate` readers, `withLatestApprovedPayload` pickers);
- supersedes older pending versions, and on rework is rewritten in place: a hashed change to a version row, which
  `main` turns into a new version instead (only `@NotHashed` fields are updated in place).

So the prototype answers "a version must be approved before it runs"; the spike answers "content must be approved
before it becomes a version". The spike drops this approach (its options C and D) because the need is that A cannot
publish.

## 5. What to keep, change or drop

| Prototype element | Verdict | Note |
|---|---|---|
| `payload_drafts` with nullable identity, source version, name unique per identity | **Keep** the draft-state columns, **drop** the name uniqueness | The spike's `payload_drafts` keeps them (the name is not checked for duplicates), adds status, author, reviewer, comment, published version, and replaces the JSON content with typed columns |
| Draft content as JSON of the form, validated at publish | **Drop** | A JSON document must be rewritten in Java at every change of the payload model. The spike stores the draft in typed columns that mirror `payloads` (option E), validated at every save (decision 8) |
| "What this draft changes" (`POST …/changes` on unsaved content) | **Keep** | On `main`: `PayloadChangeKind.of` on an in-memory candidate |
| Capability backfill on roles holding `MANAGE_` or `DELETE_` (opt-in maker-checker) | **Keep** | Same as the spike |
| APPROVE as a sibling of MANAGE | **Keep** | The spike now uses the same `APPROVE_THREAT_ARSENALS` / `Action.APPROVE`, child of `ACCESS_`: under `MANAGE_`, ticking it would also tick *Manage* (Task 0, [#9798](https://github.com/OpenAEV-Platform/openaev/issues/9798)). A pure reviewer role is possible |
| Trusted sources setting for catalogue | **Keep the idea** | Matches tech-design §9, question 1 (catalogue versions trusted) |
| `payload_approval_status` on `payloads`, `SUPERSEDED`, `latest_approved_payload_id` | **Drop** | Not needed when only approved content becomes a version |
| `PayloadApprovalGate` at ~10 read points | **Drop** | Nothing unapproved exists to gate |
| Rework rewriting a rejected row in place | **Drop** | A hashed change rewritten into an existing version row; in the spike a rejected draft stays as it is and A or B start a new draft from it (several allowed, decision 11) |
| Shared drafts editable by anyone with WRITE | **Change** | Spike: every draft is visible to every reader (decision 4), but only its author and the approvers edit it |
| No four-eyes, no review state | **Change** | Spike: `SUBMITTED` state and review queue; an approver may publish their own draft (recorded as a self-approval) or save directly with no draft (decision 1) |
| Live triggers only, nobody notified by default | **Keep**, **change** the events | Spike §4.7: draft events on the `PAYLOAD` trigger (`DRAFT_CREATED`, `DRAFT_UPDATED`, `DRAFT_SUBMITTED`, `DRAFT_REJECTED`, `DRAFT_PUBLISHED`) replace `APPROVAL_PENDING` / `REJECTED`; no scenario events, a draft is never used by a scenario |
| `ThreatArsenalDraftEditor` UX (draft selector, folded "Drafts (n)" row, naming dialog) | **Keep** | Re-point to the new API; add Submit / Withdraw, Rename and the review screen |
| `VersionApprovalPanel` (diff with last approved, Approve / Reject) | **Reuse** as the draft review screen | Diff against the draft's base instead |
