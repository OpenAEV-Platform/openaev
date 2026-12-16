---
applyTo: "**/*"
---

When reviewing code, check for issues in these categories.
Rules are defined in dedicated instruction files — refer to them for the full checklist.

## Check on Every Pull Request

Read every added line against this list, even when the change works. Flag each miss as `issue (blocking):`
and name the instruction file.

- **Comment with history**: a ticket number, an issue link or a "was / now" story in a code comment
  (code-style.instructions.md).
  - Wrong: `// #10469: skip the old findings` · Right: `// Old findings have no location`
- **Comment longer than one line, or one that restates the code** (code-style.instructions.md).
  - Wrong: `/** Updates a tenant. */` above `updateTenant(...)` · Right: no comment
- **Same logic written twice**: a loop, a query or a mapping that already exists elsewhere; name the
  existing method to reuse (backend.instructions.md › No repetition).
- **Unused code**: a method, field or parameter with no caller in the pull request (backend.instructions.md › No unused code).
- **Test without `// Arrange` / `// Act` / `// Assert`** (testing.instructions.md).
- **Literal repeated in a test** when the source has a constant: import the constant
  (testing.instructions.md › Constant sharing).
  - Wrong: `.header("X-Chat-Client-Id", id)` · Right: `.header(CHAT_CLIENT_ID_HEADER, id)`
- **Test that asserts exact message wording**: assert the status or the error code instead
  (testing.instructions.md › How Many Tests).

## Security

> Full rules: [security.instructions.md](security.instructions.md)

Key checks: `@AccessControl` on every endpoint, native `@Query` safe for tenant isolation (multi-tenancy rules 1–2), no `tenant_id` in responses, no hardcoded secrets, no raw error messages to clients.

## Performance

> Full rules: [performance.instructions.md](performance.instructions.md)

Key checks: N+1 queries, `@Fetch(FetchMode.SUBSELECT)` on collections, `FetchType.LAZY` default, `Page<T>` not unbounded `List<T>`, `ReferenceResolver` instead of `findById()` loops, `@Transactional(readOnly = true)` on reads.

## Architecture

> Full rules: [backend.instructions.md](backend.instructions.md)

Key checks: layering (Controller → Service → Repository, never skip), JPA entities never returned from controllers (use DTOs), `@Transactional` self-call (Spring proxy bypass), no new code in `openaev-framework` (deprecated), no new code in `io.openaev.rest` (legacy — use `io.openaev.api` instead), backend EE-only behavior explicitly marked with `@AccessControl(..., isEnterpriseEdition = true)` so Enterprise Edition validation is enforced.

No repetition: in production code, the same logic written twice that would change for the same reason is blocking; injector contract JSON is read in one place only.

Check that the application architecture layers are respected. Flag infractions found in existing code that was not introduced in the reviewed patch, and advise to either fix or open an issue (search for an existing issue first where possible). 

## Code Comments

> Full rules: [code-style.instructions.md › Comments](code-style.instructions.md#comments); Javadoc: [backend.instructions.md › Code Comments](backend.instructions.md#code-comments)

Key checks: read every comment the patch adds (Javadoc length, private methods, ticket numbers); the rules say what to flag.

## Multi-Tenancy

> Full rules: [multi-tenancy.instructions.md](multi-tenancy.instructions.md)
> Review skill: [review-multi-tenancy](../../.claude/skills/review-multi-tenancy/SKILL.md)

Key checks: tenant-scoped entities extend `TenantBase` and declare no Hibernate `@Filter`, entrypoints reaching a gated tenant table carry a `TxCtx`, writes name their tenant explicitly, tenant resolved in API layer and passed as argument to services (services never resolve it themselves), tenant first in repository method names and parameters, native `@Query`: `WHERE tenant_id` on a self-isolated table, a shape the inspector accepts elsewhere, no `tenant_id` in API responses (`@JsonIgnore`), unique constraints are composite `(field, tenant_id)`, background jobs run in a transaction scoped to their tenant (`TenantScopedJobRunner`) and name the tenant of every row they write, caches include tenant key. **Dual-scope entities** (Settings, User, Role, Group): implement `DualScopeBase`, nullable `tenant_id`, repository extends `DualScopeRepository`, two services (`PlatformXxxService` / `TenantXxxService`), two APIs, no unscoped `findAll()`.

## Test Quality

> Full rules: [testing.instructions.md](testing.instructions.md)

Key checks: `@Nested` + `@DisplayName` grouping, `given_X_should_Y` naming, AAA comments, OpenAEV's `@WithMockUser` (not Spring's), Fixture + Composer (no inline data), constants shared via static import (never duplicated between source and test), public endpoints tested without `@WithMockUser`.

## Frontend

> Full rules: [frontend.instructions.md](frontend.instructions.md)
> Agent: `frontend-reviewer`

Key checks: Filigran Design System components wherever the library ships one (no new `@mui/*` import of a replaced component without `fds:keep-mui <reason>`, no local look-alike), no `alpha()` on token colours (use `tint()`), no hardcoded colour, radius, spacing or font size (theme or tokens), no MUI for layout (native HTML), `sx` on MUI / `style` on library components (no `makeStyles`), `t()` called early, auto-generated `api-types.d.ts` (no manual types), feature-flagged behavior uses the correct frontend flag check, and EE-only UI/actions are gated by frontend Enterprise Edition validation (typically `useEnterpriseEdition().isValidated`).

## Chaining Engine

> Full rules: [chaining-engine.instructions.md](chaining-engine.instructions.md)
> Review skill: [review-chaining-engine](../../.claude/skills/review-chaining-engine/SKILL.md)
> Agent: `chaining-engine-reviewer`

Key checks: step lifecycle (TEMPLATE → READY → RUN → END), `workflowService.isWorkflowEnded()` guard before execution, queue interactions only via `QueueChainingService`, global state updated before local propagation, time delays via `StepDelayQueueService` (never `Thread.sleep()`), `@WorkflowUpdateEvent` on inject-mutating methods.
EE check: chaining EE-only endpoints/operations are explicitly marked with `@AccessControl(..., isEnterpriseEdition = true)` so AccessControlAspect enforces Enterprise Edition license validation.

## CI

> Full rules: [ci.instructions.md](ci.instructions.md)

Key checks: no `${{ }}` expression inside a `run:` script or a `github-script` `script:` (pass it through the step `env:` and read a quoted `"$VAR"`), secrets never written into script text, arguments built as bash arrays rather than pre-quoted strings passed between steps.

## Refactoring in Progress

> Ongoing work: [AGENTS.md › Before Starting a Task](../../AGENTS.md#before-starting-a-task)
> Findings: [findings-refactoring.instructions.md](findings-refactoring.instructions.md)

Key checks: a PR that is not part of an open `refactoring-in-progress` issue and changes the paths it covers,
or builds on the model it replaces, is blocking until the refactoring owners agree. On findings, no new reader or
writer of what the refactoring removes.

## Documentation

> Agent: `docs-reviewer`

Key checks: a change to a mechanism documented in `docs/` (tenant isolation, attack path, injector and collector contracts, translations, REST API, bulk snapshot export: see `docs/README.md`) updates the matching page in the same PR or links a follow-up doc issue. The user documentation is generated at https://filigran.io/docs/ from the code: never ask for a user page in `docs/`. A new endpoint is documented by Swagger only; a change to an endpoint with its own section in `docs/rest-api.md` updates that section.

## Follow-ups

- A point a PR leaves for later has its own issue, linked in the thread; ask for the link when it is missing

## Review Style

- Use **conventional comments**: `suggestion:`, `issue:`, `todo:`, `nitpick:`, `praise:`
- Add `(blocking)` or `(non-blocking)` decoration
- Be specific, actionable, explain the "why"
- When flagging a rule violation, mention which instruction file defines the rule
- Say what goes wrong for the user, with the concrete case ("a late report adds a second COMPLETE trace")
- Point to existing code to follow (class or file) and ask whether the same fix is needed where the same pattern repeats
- A few points per PR, most important first; phrase non-blocking points as questions ("Could we ...?")
