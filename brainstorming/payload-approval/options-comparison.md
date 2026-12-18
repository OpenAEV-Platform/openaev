# Payload Approval: option A or option E

**Status**: summary for the team. Both options answer the same need: an author drafts payload content, an approver
(*Approve content* right) publishes it, and nothing unapproved can run. Sources:

- **Option A**: Johanah Lekeu's design on branch `approval-path-same-table` (`098214cb23`), summed up in
  [tech-design.md](./tech-design.md) §10;
- **Option E**: the [draft spike](./draft-entity-spike.md) §4, [tech-design.md](./tech-design.md) §2–§9, and
  the draft model as built (draft PR #10645).

## In one line each

- **Option A**: a draft is a `payloads` row with a status; every reader of `payloads` learns to skip drafts.
- **Option E**: a draft lives in its own tables that mirror `payloads`; no reader of `payloads` changes.

## Functional view

What the user sees. Rows marked *(scope)* are choices of each study, not limits of the option: either option could
take the other's answer.

| | Option A | Option E |
|---|---|---|
| Statuses | `DRAFT`, `PENDING_APPROVAL`, `APPROVED`, `NOT_APPROVED`, added to `payload_status` beside `UNVERIFIED` / `VERIFIED` / `DEPRECATED` | `DRAFT`, `SUBMITTED`, `REJECTED`, `PUBLISHED`, on the draft only; `payload_status` unchanged |
| Author's flow | Edit a draft, **publish** it: it becomes `PENDING_APPROVAL` | Edit a draft, **submit** it; can withdraw it to edit again |
| Approver's flow | Approve or reject a pending version; their own publish is approved at once | Publish or reject a submitted draft; publish their own draft; save directly with no draft |
| Draft name | None: a draft shows its base's version number | Required, renamable, not unique (decision 17) |
| Where a draft shows | Under the payload, in the History tab only; hidden from the version pickers | Drafts tab of the action, "Has a draft" on the card, review queue |
| Version it came from | Inferred from identity and status | Named explicitly, kept if that version is deleted (tech-design §9, question 9) |
| Two drafts off one version | First published wins; the second **drops the first's changes** with no warning *(scope)* | `409 DRAFT_STALE`, then a rebase with conflict resolution *(scope)* |
| Rejected content | Final; the fix restarts from the latest approved version and loses the rejected content | Final; a redraft copies the rejected draft and links it |
| History | Every draft save logged (`DRAFT_SAVE`), plus approve and reject | Lifecycle steps only (create, submit, reject, publish…), not each edit (decision 14) |
| Notifications | A draft is a `Payload`, so the generic `CREATE` / `UPDATE` events fire on every draft save and reach payload triggers, unless the engine learns to skip drafts | Dedicated `DRAFT_*` events on the payload trigger; the generic events never see a draft (spike §4.7) |
| Payloads created before the feature | Stay runnable through an exception in the filters for their `UNVERIFIED` / `VERIFIED` statuses | Stay runnable as they are: every version is trusted |
| Behaviour on day one | New local payloads start `DRAFT`, not runnable, for every author | Nothing changes until an admin removes *Approve content* from a role |
| Copies, customizations, imports, scenario import | Not covered by the study *(scope)* | Go through drafts without *Approve content* (tech-design §5) |
| Catalogue and collector payloads | Catalogue out of scope; collector rule left open | Trusted, no draft (tech-design §9, questions 1 and 4, to confirm with product) |

## Technical view

| | Option A | Option E |
|---|---|---|
| Schema | Changes `payloads`: 3 columns, 4 status values, the unique index made partial (`WHERE payload_status != 'DRAFT'`); a second pointer, `latest_approved_payload_id`, on `payload_identities` | 9 new tables (`payload_drafts`, 4 child tables, 4 link tables), as built in #10645; `payloads` untouched |
| Java model | Unchanged classes; `payload_status` carries two meanings (catalogue trust and approval) | `PayloadDraft` and 6 subclasses, 4 child entities: an independent copy of `Payload` |
| Readers of `payloads` to change | About 7 (contract search for injects, version list and move check, numbering, latest-version listener, change guard, history diff), plus a new approval check at launch, in the executor and at implant fetch | None (tech-design §5) |
| Contract | A draft is a `Payload`, so it gets an injector contract: contract searches, inject API and exports must skip it | No contract until publish |
| What stops unapproved content from running | Filters in every reader, and a run-time check at three points as a safety net | A draft is not a payload, so nothing can run it. Publishing needs *Approve content*; an architecture test checks every write path |
| Failure mode | **Fails open**: a reader that forgets the filter offers or runs unapproved content | **Fails closed**: a field missing from the draft model fails the mirror test in CI |
| What keeps it correct over time | Review discipline on every new query of `payloads` | The mirror test (reflection over every field) and the migration rule: a change to a content column of `payloads` changes the draft tables in the same migration |
| Publish | Gives the row its real number, under the existing identity lock | Maps the draft to the existing save input and runs `main`'s save path as the approver |
| Extra code to bridge | None | A mapper and a transient `Payload` so validation, diff, bump and merge read a draft (reuse-api-ui.md §1) |
| Migration risk | On a large, busy table: the unique index is rebuilt, and old code may read the new status values during a rolling deploy | New tables only (`IF NOT EXISTS`); `content_changes` gains nullable columns |
| Tenant isolation | Inherited from `payloads` | One new tenant table, `payload_drafts`, guarded and tested in #10645 |

## Cost view

Neither study has a day estimate or a task split. Cost is given in what each option touches, and in what it keeps
costing after delivery.

| | Option A | Option E |
|---|---|---|
| Build | Fewer new files, spread over existing code: a migration on `payloads`, the status values, about 7 readers, an approval service read at 3 enforcement points, publish / approve / reject / discard routes, history changes, two frontend status components and the pickers. Not split into tasks yet | More new code, mostly apart from existing code: the draft model, a mapper, the draft and review API and UI, rebase, history and notifications (tech-design §3–§8). Not split into tasks yet |
| Done so far | Design | Design, and the draft model: 9 tables, mirror and isolation tests (20 files, about 1,300 lines, draft PR #10645) |
| Each later change to the payload model | No extra cost | Each new or changed content column is written twice (payload and draft) in one migration; the mirror test names what is missing |
| Each later reader of `payloads` | Must remember to skip drafts; nothing catches an omission | No extra cost |
| Review | Every PR that reads `payloads` needs a reviewer who knows about drafts | Only PRs that change the payload model: the mirror rule |
| A mistake | Unapproved content runs in a customer simulation: a security defect no test catches by default | A field missing from drafts: the mirror test fails in CI, before merge |

## Open questions

Sources: tech-design §9, spike §4.7, draft PR #10645, and the open-questions table of the option A write-up.

**For both options**, product questions to settle whatever the storage:

| # | Question | Option A | Option E |
|---|---|---|---|
| 1 | Does a tenant approve **catalogue versions**, or trust the Filigran release? | Open: the study covers locally authored payloads only | Proposed: trusted, a catalogue install publishes with no draft; a tenant who wants control customizes, which goes through a draft. To confirm with product |
| 2 | Are **collector payloads** approved automatically, or reviewed? | Open | Proposed: trusted service account, no draft. To confirm with product. The prototype went both ways: "Pending" first (collectors bring third-party scripts), then auto-approved (`4cec3d96d3`) |

**For option A only**, from its own table:

| # | Question | Where it stands |
|---|---|---|
| 3 | Store the **factory approvals** (`release_approver`)? | Open, depends on question 1. Out of scope for option E |
| 4 | Which parts of the **prototype** are kept? | Partly decided: not its schema; its capability shape and its three enforcement points are kept |
| 5 | Does a draft name the **version it came from**? | The study infers it from identity and status. Decided since for the design (tech-design §9, question 9): a draft names it, so option A would need an explicit pointer |
| 6 | Does the Versions tab show a **pending or rejected version** greyed out, or hide it? | Open, a product call |
| 7 | Review of the **migrations on existing tables** (partial unique index on `payloads`, new `content_changes` column) | Not reviewed with `review-migration` yet |

Beyond these, the topics the study does not cover are listed in the next section.

**For option E only**, all technical; the rest of tech-design §9 and the spike's 21 decisions are answered:

| # | Question | Where it stands |
|---|---|---|
| 8 | Do the four draft **link tables carry `tenant_id`**? | Open in #10645: none do, after the `contract_output_elements_tags` precedent, while the `add-tenant-table` skill expects a link table to carry its tenant. Decides whether that migration changes before review |
| 9 | Do non-admins receive **payload notifications** on `main`? | Read in code: no, the recipient check reads the deprecated `ACCESS_PAYLOADS`. To confirm with a failing test, then fix before draft notifications |
| 10 | **Instance triggers** follow one version; two events (`CREATE` and `DRAFT_PUBLISHED`) at publish | Left to the notification-trigger work (spike §4.7): store the identity in the trigger; two events accepted for now |
| 11 | The legacy **`/api/payloads` routes** (client-python) publish without review | Decided as a known bypass, kept for now (decision 5); needs a follow-up |

**First to settle**: questions 1 and 2 block both options and need product. For option E, question 8 comes next,
before #10645 is reviewed.

## What option A still has to settle

Option E's 21 decisions (spike §7) and its design (tech-design §2–§9), checked against the option A write-up on
`approval-path-same-table`; notes kept outside that write-up are not counted. Groups go from the highest risk down.

**Could let unapproved content run**:

| Topic | Option A | Option E |
|---|---|---|
| Readers outside the filter list | Covers the inject picker, version list and move. Not covered: other contract searches, the inject API called with a contract id, exports, Elasticsearch indexing and global search | None: a draft has no `payloads` row and no contract |
| Matching by content hash | A draft row gets `payload_content_hash`: scenario import re-matching and "already installed" detection could match a draft | A draft has no hash |
| Legacy `/api/payloads` (client-python) | Not covered: do its creates land as `DRAFT`, or skip review? | A named bypass, listed in the architecture test (decision 5) |
| Imports | Not covered | `IMPORT` draft without *Approve content*; a scenario import with an unmatched payload is refused as a whole (decisions 7, 18) |
| Notifications | Not covered: the generic `CREATE` / `UPDATE` events reach payload triggers on every draft save | `DRAFT_*` events; the generic events never see a draft (tech-design §7) |
| Test-run a draft | Hidden from the pickers; atomic testing not covered | Refused in every form (decision 6) |

**Rights and rollout**:

| Topic | Option A | Option E |
|---|---|---|
| Day one | Not covered: every new local payload starts `DRAFT`, so every author is blocked until roles change | A migration gives *Approve content* to every role that writes today: nothing changes until an admin removes it |
| Feature flag | Not covered | `PAYLOAD_APPROVAL` hides the routes and the write gate until the UI ships |
| Place of the capability | "Sibling of `ACCESS_`"; its place in the role form and its link to `MANAGE_` not covered | Under `ACCESS_`, not `MANAGE_`: a reviewer-only role is possible |
| Author of the version | Only `approved_by` is stored | The drafter; the publisher is recorded as reviewer (decision 3) |
| Editing someone else's draft | Grants cover drafts; who may edit whose draft not covered | The author while open; an approver also while in review (decision 4) |
| Withdraw a pending version | Not covered: only a `DRAFT` can be discarded | The author withdraws, edits, resubmits |

**Lifecycle**:

| Topic | Option A | Option E |
|---|---|---|
| Publish with only `@NotHashed` changes | Not covered: new number, or overwrite of the approved row? | Updates the version in place, recorded as `DRAFT_PUBLISH` |
| Validation | Not covered | Full, at every save: a draft is always complete (decision 8) |
| Customized copies | Independent once approved; the revoked-base rule at copy time and the base update not covered | Refused while the Filigran base is revoked; a base update without the right becomes a draft (decision 9, tech-design §5) |
| Payload deleted or uninstalled with open drafts | Only discarding one draft is covered | Drafts deleted with it, after a count and a confirmation (decision 10) |
| Rejected content piling up | Not covered: each rejected row stays in `payloads` with its contract | Rejected drafts kept as the review record, outside `payloads` (decision 19) |
| History of a discarded draft | Not covered: the new FK points to a row that is hard-deleted | Rows kept, draft link set to null, name kept (decision 15) |
| A new payload with only a draft | Not covered: is an identity with only a `DRAFT` row listed in the Threat Arsenal? | No card until publish; a list of new-payload drafts for approvers |

**Review**:

| Topic | Option A | Option E |
|---|---|---|
| Review screen | Approve and reject listed; what the reviewer compares against not covered | Diff against the base, preview of the bump |
| Finding what waits | Not covered | "Waiting for review" facet, counter, queue |
| Two drafts off one version | First publish wins, by choice; the loss of the first's changes is not discussed | `409 DRAFT_STALE`, then a rebase |

**Delivery**: option A has no test strategy yet: nothing guards its list of readers the way the architecture test
and the mirror test guard option E.

**Where to start**: the first group (reach of contracts and search, hash matching, legacy routes, imports,
notifications) is what option A's safety rests on; settle it first with its author. Several other rows can take
option E's answer unchanged: author of the version, validation at save, the rollout migration and the flag.

## Reading

- **Option A is cheaper to start** and adds no second model, but its safety rests on a list of readers that grows
  with the code, and a gap in it is silent.
- **Option E costs more up front** (a mirrored model, a mapper) and a little on every payload model change, but its
  safety depends on no one remembering anything: a draft is not a payload. That is why the tech design chose it.
- The *(scope)* rows (stale check and rebase, copies and imports, named drafts) are product choices either option
  can take: they should not weigh on the choice of storage.
