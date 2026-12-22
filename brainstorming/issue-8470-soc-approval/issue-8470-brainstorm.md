# SOC approval for scenarios from OpenCTI Security Coverages

> **Status: in development (MVP 0).** Read this file before touching scenarios, tenant settings or the
> Security Coverage import.

| Issue | Scope |
| --- | --- |
| #8470 | Tenant setting, and imported scenarios created as Awaiting approval |
| #8471 | Awaiting approval chip, and approval by Launch |
| #10107 | Later: how approvers are notified |
| #10108 | Later: Overdue after 3 days, status filter |

## What and why

A tenant can require a SOC (Security Operations Center) approval for the scenarios created from automated
OpenCTI Security Coverages. When the rule is ON, such a scenario is created **Awaiting approval**: its schedule
is kept but inactive, and nothing runs until a user with the Launch right launches it. When the rule is OFF, and
for manual Security Coverages and scenarios created in OpenAEV, nothing changes. The rule needs an Enterprise
Edition license and the right to edit the tenant settings, and every change is audited.

## Scope

| MVP 0 (built now) | Not built yet |
| --- | --- |
| Per-tenant rule in **Settings › Customization › Security Coverage**, OFF by default | Notification of approvers (#10107) |
| Imported scenario created Awaiting approval when the rule is ON, schedule kept but inactive | Overdue state and status filter (#10108) |
| Scheduler and jobs ignore a waiting scenario | Reject |
| OpenCTI updates refresh the content, never the waiting state | Approvers group chosen on the settings page |
| Awaiting approval chip in the scenario header and list | Check that an inject can run before Launch |
| Launch is the approval and the only way out | Statuses sent to OpenCTI |
| Audit of the approval and of the launch of a waiting scenario | |
| Audit of every change of the rule | |
| | Renaming Not planned to On Demand |
| | Bulk Launch |

## Lifecycle

```mermaid
stateDiagram-v2
    state rule <<choice>>
    state "Awaiting approval" as Awaiting
    [*] --> rule : created from an automated OpenCTI Security Coverage
    rule --> Awaiting : rule effective ON
    rule --> Scheduled : rule OFF, schedule, as today
    rule --> NotPlanned : rule OFF, no schedule, as today
    Awaiting --> Scheduled : Launch, schedule kept
    Awaiting --> NotPlanned : Launch, no schedule
    Awaiting --> [*] : Delete, as today
    Scheduled --> NotPlanned : Stop or end of duration, as today
```

## Rules every contributor must respect

1. The waiting state is the column `scenario_awaiting_approval` of `scenarios`. It is written only by the
   OpenCTI import (set at creation) and by the Launch (cleared, in the transaction of the Launch, so a failed
   Launch keeps the scenario waiting). It is never part of an input DTO and never changed by a scenario update
   endpoint.
2. Anything that starts a scenario on its own (scheduler, jobs) or clears its recurrence (cleanup of outdated
   recurrences) must ignore a scenario that is awaiting approval.
3. Effective value of the rule = feature flag `OCTI_APPROVAL_SCENARIO_PROCESS` AND active Enterprise Edition
   license AND stored value. Always read it through `TenantSettingsService`, never from the `Setting` row
   directly.
4. A change of the rule only applies to scenarios created afterwards. Never update existing scenarios in bulk
   when the rule changes.
5. A manual (one-shot) Security Coverage never waits. A Security Coverage is automatic when its
   `auto_enrichment_disable` property is absent or false. `internal.mode` of the enrichment message is not
   used.
6. In new code, do not derive the scenario status from `scenario_recurrence` alone: awaiting approval takes
   precedence over Scheduled and Not planned.
7. The Launch of a waiting scenario is audited twice: the usual launch event (who launched which scenario,
   logged by the `@AccessControl` aspect) and an approval event (who approved it, `scenario_awaiting_approval`
   true to false). A launch that approves nothing (the scenario was not waiting, or the launch is refused)
   records no approval event.
8. The Launch of a waiting scenario that keeps a schedule moves it to start from the Launch: `recurrenceStart`
   is set to the Launch and `recurrenceEnd`, when present, is shifted by the same amount. Waiting does not
   consume the duration of the schedule.
9. The waiting behaviour (scheduler filters, release by Launch) never reads the rule, the license or the
   feature flag: a waiting scenario stays waiting after the rule is turned OFF or the license expires.
10. An OpenCTI update never changes the waiting state nor the schedule of a waiting scenario.
11. MVP 1 items are out of scope until their own issue is taken.

## Code map

Items marked *new* do not exist yet: the chunk named next to them adds them.

| Concept | Location |
| --- | --- |
| Feature flag | `PreviewFeature.OCTI_APPROVAL_SCENARIO_PROCESS` (*new*, chunk 2) |
| Setting key | `TenantSettingKeys.SECURITY_COVERAGE_REQUIRE_SOC_APPROVAL` (*new*, chunk 2) |
| Effective value of the rule | `TenantSettingsService.isSocApprovalRequired` (*new*, chunk 2) |
| Endpoints | `GET` and `PUT` `TENANT_PREFIX/tenant-settings/security-coverage` in `io.openaev.api.tenant_settings.SecurityCoverageSettingsApi` (*new*, chunk 2), not in the legacy `io.openaev.rest.settings.TenantSettingsApi` |
| Column and entity field | `scenarios.scenario_awaiting_approval`, `Scenario.awaitingApproval` (*new*, chunk 3) |
| Scheduler filter | `ScenarioSpecification.notAwaitingApproval` (*new*, chunk 3), used by `ScenarioService.recurringScenarios` |
| Creation hook | `SecurityCoverageService.createAndInitializeScenario` |
| Release | `ScenarioLaunchService.launch`, which calls `ScenarioService.releaseFromApproval` (*new*, chunk 4) |
| Launch audit | `AccessControlAuditLogAspect` (`LAUNCH` logged as `STATUS_CHANGE`), unchanged |
| Approval audit | `AuditLogger.logEvent` from `ScenarioService.releaseFromApproval` (*new*, chunk 4) |
| Settings page | `openaev-front/src/admin/components/settings/security_coverage/SecurityCoverage.tsx` (*new*, chunk 2) |
| Settings menu | `openaev-front/src/admin/components/settings/CustomizationMenu.tsx` |
| Status chip | `openaev-front/src/admin/components/scenarios/scenario/ScenarioStatus.tsx` |

## Known limits of MVP 0

- Nobody is notified: approvers find waiting scenarios in the scenario list.
- A waiting scenario stays waiting forever: there is no Overdue state.
- There is no Reject: the user deletes the scenario, and the next OpenCTI update creates a new one that waits
  again.
- Launch works as today: a scenario with only placeholder injects can be launched.
- OpenCTI is not told that a scenario waits.
- After Stop or the end of the duration, an approved scenario is re-armed by the next OpenCTI update.
- Dashboards, the status filter and the Elasticsearch-backed widgets still show Scheduled or Not planned for a
  waiting scenario.
- The schedule dates are those of the import, so a recurrence may already be over at Launch time.

## Glossary

| Term | Meaning |
| --- | --- |
| Awaiting approval | State of an imported scenario that nothing starts until a user launches it |
| Automatic Security Coverage | A coverage whose `auto_enrichment_disable` property is absent or false: OpenCTI sends updates on its own |
| Manual Security Coverage | A one-shot coverage (`auto_enrichment_disable` true): it never waits |
| Effective value of the rule | Feature flag AND Enterprise Edition license AND stored value, read through `TenantSettingsService` |

## Maintenance

- Update this file when a chunk is merged: status, code map (remove the *new* marks), known limits.
- If a name changes during development, fix it here in the same pull request.
- When the feature ships, prune this folder and promote its durable content to
  [`docs/docs/development/`](../../docs/docs/development/), as [`brainstorming/README.md`](../README.md) says.
