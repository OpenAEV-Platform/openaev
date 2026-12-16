---
applyTo: "**/*"
description: "Review checklist for every pull request; domain rules live in the matching instruction files"
---

# Code Review

Domain rules (backend, tenancy, tests, frontend...) come from the instruction file that matches each changed
file. This file adds what every pull request is checked for.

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
  - Wrong: a second read/write/flush loop copied from `XtmOneProxyApi` · Right: call the existing helper
- **Unused code**: a class, method, field, parameter or constant with no caller in the pull request
  (backend.instructions.md › No unused code).
  - Wrong: `public boolean isExternal()` added and never called · Right: add it with its first caller
- **Test without `// Arrange` / `// Act` / `// Assert`** (testing.instructions.md).
- **Literal repeated in a test** when the source has a constant: import the constant
  (testing.instructions.md › Constant sharing).
  - Wrong: `.header("X-Chat-Client-Id", id)` · Right: `.header(CHAT_CLIENT_ID_HEADER, id)`
- **Test that asserts exact message wording**: assert the status or the error code instead
  (testing.instructions.md › How Many Tests).
  - Wrong: `assertThat(trace.getMessage()).isEqualTo("Agent busy")` · Right: `assertThat(trace.getStatus()).isEqualTo(BUSY)`
- **Enterprise Edition**: an EE-only endpoint carries `@AccessControl(..., isEnterpriseEdition = true)`; EE-only UI
  is gated by `useEnterpriseEdition().isValidated`.
- **Documentation**: a change to a mechanism documented in `docs/` (tenant isolation, attack path, injector and
  collector contracts, translations, REST API, bulk snapshot export) updates that page in the same PR or links a
  follow-up doc issue. Never ask for a user page in `docs/`: the user documentation is generated at
  https://filigran.io/docs/ from the code. A new endpoint is documented by Swagger only; a change to an endpoint
  with its own section in `docs/rest-api.md` updates that section.
- **Architecture layers in existing code**: a layering infraction the PR did not introduce is still flagged, as
  `suggestion (non-blocking):`, asking to fix it or open an issue (search for an existing one first).
- **Refactoring in progress**: a PR that changes code covered by an open `refactoring-in-progress` issue, or builds
  on the model it replaces, is blocking until the refactoring owners agree.
- **Follow-ups**: a point the PR leaves for later has its own issue, linked in the thread; ask for the link when it
  is missing.

## Do Not Flag

- `skipRBAC = true` with a comment giving the reason
- `@JsonIgnore` on JPA entity relations (never on output DTOs)
- `FetchType.EAGER` on `capabilities` / `permissions` collections (RBAC performance)
- A migration using the default tenant UUID `2cffad3a-0001-4078-b0e2-ef74274022c3` (seed data)
- Hardcoded credentials in test mock setup
- Legacy `io.openaev.rest` controllers passing the tenant to services
- Other issues in code the pull request does not change (layering infractions excepted, see above)

## Review Style

- Conventional comments: `issue (blocking):` for a broken rule, a bug or a security gap; `suggestion (non-blocking):`
  for a better way; `nitpick (non-blocking):` for taste; `praise:` for a pattern worth repeating.
- Say what goes wrong for the user, with the concrete case ("a late report adds a second COMPLETE trace").
- Name the existing class or method to follow, and ask whether the same fix is needed where the pattern repeats.
- A few points per PR, most important first; phrase non-blocking points as questions ("Could we ...?").
