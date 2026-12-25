# ADR-028: Payload drafts are payload rows with an approval status

|  |  |
| --- | --- |
| Status | Proposed |
| Related | https://github.com/OpenAEV-Platform/openaev/issues/9797, [tech design](../brainstorming/payload-approval/tech-design.md) §2 |

## 1. Context

Tenants want maker-checker on Threat Arsenal content: an author drafts a payload or a new version, and only a user
holding *Approve content* makes it runnable. Payloads are versioned on `main` (ADR-020): one `payloads` row per
version, each with its own injector contract, numbered from the content hash (ADR-021). The question is where the
content lives between the first save and the approval, so that nothing unapproved can run.

## 2. Decision drivers

1. **Unapproved content never runs**: not in an inject, an atomic testing, an implant fetch or an export.
2. **One payload model to evolve**: numbering, hash, files, diff and history stay single.
3. **Nothing changes for a tenant that does not want maker-checker.**
4. **Cost to build and to keep**.

## 3. Considered options

### Option A: a draft is a `payloads` row with an approval status

**Pros**: reuses the whole payload model; numbering waits until publish through a partial unique index, so drafts
take no number. **Cons**: every reader that offers a version to run must skip rows that are not approved, and a
reader that forgets fails open; `payload_status` carries two meanings.

### Option B: a `payload_drafts` table holding the content as JSON

**Pros**: `payloads` untouched. **Cons**: every change to the payload model rewrites JSON documents in Java, with no
database constraint to catch a mistake. Dropped early.

### Option C: no draft, an approval status on each version

**Pros**: smallest change. **Cons**: every edit is a numbered version at once, with no place to work before review.
Dropped early.

### Option D: the prototype's hybrid, JSON drafts then a pending version

**Cons**: B's cost for drafts, plus its own versioning model, incompatible with `main`. Dropped early.

### Option E: typed tables that mirror `payloads`, no version, no contract

**Pros**: a draft cannot run by construction; no reader of `payloads` changes; a missing field fails a reflection
test in CI. **Cons**: a second copy of the payload model (about nine tables, six subclasses, a mapper), and every
content column change made twice.

### Option E′: draft rows in `payloads` with no version and no contract

**Cons**: A's filtering cost, and breaks `NOT NULL` on `payload_version`. Dropped early.

## 4. Decision

We chose **Option A** because it keeps one payload model (driver 2) and, once numbering waits until publish, its cost
is a closed list of readers to change rather than a second schema to keep in step.

- `payload_status` gains `DRAFT`, `PENDING_APPROVAL`, `APPROVED`, `NOT_APPROVED`; existing rows become `APPROVED`.
- The unique index on `(payload_identity, payload_version)` excludes `DRAFT` rows; the real number is given at
  publish, under the identity lock.
- `payload_identities.latest_approved_payload_id` is what pickers show; a `PayloadApprovalService` refuses a version
  that is not approved at the launch check, the executor and the implant fetch, as revocation does.
- `APPROVE_THREAT_ARSENALS`, child of `ACCESS_THREAT_ARSENALS`, is given to every role that writes today.

## 5. Consequences

### Positive

- Hash, diff, files, contract and history work on a draft unchanged; no mapper, no mirror test.

### Negative / trade-offs

- Safety rests on the list of readers that skip non-approved rows: a new reader that forgets the filter offers or
  runs unapproved content, and no test catches it by default.
- A migration on `payloads`, a large table: the unique index is rebuilt, and pods of the previous release may read the
  new status values during a rolling deploy.

### Neutral

- Maker-checker starts only when an admin removes *Approve content* from the authors' roles.
