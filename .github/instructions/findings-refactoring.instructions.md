---
applyTo: |
  openaev-api/src/main/java/io/openaev/finding/**,
  openaev-api/src/main/java/io/openaev/rest/finding/**,
  openaev-api/src/main/java/io/openaev/service/finding/**,
  openaev-api/src/main/java/io/openaev/output_processor/FindingCapableOutputProcessor.java,
  openaev-api/src/main/java/io/openaev/utils/mapper/FindingMapper.java,
  openaev-api/src/main/java/io/openaev/migration/*inding*.java,
  openaev-model/src/main/java/io/openaev/database/model/Finding.java,
  openaev-model/src/main/java/io/openaev/database/model/FindingKey.java,
  openaev-model/src/main/java/io/openaev/database/model/FindingLocation.java,
  openaev-model/src/main/java/io/openaev/database/model/FindingLocationKeys.java,
  openaev-model/src/main/java/io/openaev/database/model/FindingOccurrence.java,
  openaev-model/src/main/java/io/openaev/database/model/FindingStatus.java,
  openaev-model/src/main/java/io/openaev/database/repository/FindingRepository.java,
  openaev-model/src/main/java/io/openaev/database/repository/FindingLocationRepository.java,
  openaev-model/src/main/java/io/openaev/database/repository/FindingOccurrenceRepository.java,
  openaev-model/src/main/java/io/openaev/database/specification/FindingSpecification.java,
  openaev-model/src/main/java/io/openaev/database/raw/RawFindingIndexing.java,
  openaev-model/src/main/java/io/openaev/engine/model/finding/**,
  openaev-front/src/actions/findings/**,
  openaev-front/src/admin/components/findings/**,
  openaev-front/src/admin/components/simulations/simulation/findings/**,
  openaev-front/src/admin/components/scenarios/scenario/findings/**,
  openaev-front/src/admin/components/atomic_testings/atomic_testing/AtomicTestingFindings.tsx
---

# Findings Refactoring (in progress)

> **Temporary.** Epic [#7848](https://github.com/OpenAEV-Platform/openaev/issues/7848) is rebuilding the Finding
> model, one chunk per sub-issue, labeled `refactoring-in-progress`. Delete this file, the `CLAUDE.md` files that
> import it and `.claude/rules/findings-refactoring.md` in the pull request that closes the epic.

Until the epic is closed, its design takes priority over any other task on findings: a feature or a fix is built
on the target model below, never on the one being removed.

## The Design Is Decided

Senior and staff engineers validated the design of #7848. It is not open for discussion: do not question it,
propose an alternative, or reopen one of its decisions, in code, in a pull request description or in a review
comment. The decisions below are settled:

- the identity is Type + normalized Value + Location, per tenant; the inject is not part of it;
- a location is one asset or one user (phishing), never a team or an asset group;
- a team-only finding (linked to teams, with no asset nor user) could exist before this refactor, and no longer can.
  The conversion put the existing ones on the `unknown` location, not on each user of the team: the users of the team
  at the migration are not necessarily those at the detection;
- no legacy model is kept in parallel and no feature flag exists for this refactor: every reader moves to the new
  model, and existing dashboards and API read it directly;
- deleting an inject sets the inject of its occurrences to null: neither the occurrence nor the finding is deleted;
- findings and occurrences are never deleted by the platform; only a user deletes a finding, with its occurrences,
  through `DELETE /api/tenants/{tenantId}/findings/{id}` or the bulk delete (#10456);
- the finding index counts occurrences, not findings.

A reviewer does not flag these decisions, or code that follows them, as an issue. An agent that hits a case the
design does not cover, or a bug in it, stops and tells the user: the question goes to the assignees of #7848, it
is never settled by changing the design in another pull request.

## Before Changing a Findings File

1. Read epic #7848 and its open sub-issues: `gh api repos/OpenAEV-Platform/openaev/issues/7848/sub_issues`.
2. List the open pull requests of the refactoring: `gh pr list --repo OpenAEV-Platform/openaev --state open --search "7848"`.
3. **Stop and tell the user, with links,** when the change touches code that an open chunk pull request modifies,
   or when the task needs a part of the old model listed below. Let the user agree with the assignees of #7848
   first; never work around the refactoring.

When reviewing a pull request that touches these files and is not part of #7848, check the same points and flag
any conflict as blocking.

## Target Model

- **Identity**: a finding is Type + Value + Location (`FindingLocation` entity, identity computed in
  `io.openaev.finding.identity`). The same type and value on another location is another finding. The same
  detection on the same location is one finding.
- **Occurrences**: the inject is no longer part of the identity. Each detection is a `FindingOccurrence` (inject,
  field) of the finding. Readers reach injects, simulations and scenarios through the occurrences.
- **Single write path**: every write goes through `FindingService` (`rest/finding`):
  `recordFindingsByInject` for detections, `generateFindings` for a structured output. It delegates to
  `FindingRecordingService`, the only writer, and retries once when two batches create the same row; never call
  `FindingRecordingService` directly, and never save a `Finding` from another service.
- **First seen / Last seen**: computed from the execution date of the injects of the occurrences, never from
  `updated_at`.

## Removed by Chunk 7

Chunk 7 ([#9680](https://github.com/OpenAEV-Platform/openaev/issues/9680)) dropped the old model. Never bring it
back:

- `finding_inject_id`, `finding_field`, `finding_labels` and the old unique constraint: use the occurrences;
- `findings_assets`, `findings_teams`, `findings_users`: use the location (`finding_asset`, `finding_user`,
  `finding_teams` of its user);
- the Finding foreign key of `phishing_results`: use the occurrence;
- the Elasticsearch trigger on `findings_assets`.

Chunk 6 ([#9679](https://github.com/OpenAEV-Platform/openaev/issues/9679)) replaces the Type + Value grouping of
`FindingDistinctSearchService` with the finding records: do not extend that grouping.
