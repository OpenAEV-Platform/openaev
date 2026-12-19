# Review Agents

Rules live in `.github/instructions/`; these agents hold the review procedure only.

## Specialized Agents

| Agent | Role | Reads | Follows |
|---|---|---|---|
| [Code Reviewer](code-reviewer.agent.md) | General-purpose review: architecture, conventions, readability, delegation | `AGENTS.md` → `copilot-instructions.md` → `code-review.instructions.md` | `review-code` skill |
| [API Reviewer](api-reviewer.agent.md) | Audit API layer: controllers, DTO contracts, Swagger, compatibility | `AGENTS.md` → `copilot-instructions.md` → `api.instructions.md` | n/a |
| [Frontend Reviewer](frontend-reviewer.agent.md) | Audit component patterns, design system adoption, forms, MUI, i18n, permissions | `AGENTS.md` → `copilot-instructions.md` → `frontend.instructions.md` | `review-frontend` skill |
| [Migration Reviewer](migration-reviewer.agent.md) | Audit Flyway migration safety, idempotency, tenant isolation, rollout risk | `AGENTS.md` → `copilot-instructions.md` → `migration.instructions.md` | `review-migration` skill |
| [Multi-Tenancy Reviewer](multi-tenancy-reviewer.agent.md) | Audit tenant isolation, cross-tenant leaks, filter bypasses, migration safety | `AGENTS.md` → `copilot-instructions.md` → `multi-tenancy.instructions.md` | `review-multi-tenancy` skill |
| [Performance Reviewer](performance-reviewer.agent.md) | Audit N+1, lazy loading, query efficiency, pagination | `AGENTS.md` → `copilot-instructions.md` → `performance.instructions.md` | `review-performance` skill |
| [ORM Reviewer](orm-reviewer.agent.md) | Audit ORM doctrine: write correctness (listener chain), native-query justification, composite keys, test methodology | `AGENTS.md` → `copilot-instructions.md` → `orm.instructions.md` | n/a |
| [Security Reviewer](security-reviewer.agent.md) | Audit auth, RBAC, data exposure, secrets | `AGENTS.md` → `copilot-instructions.md` → `security.instructions.md` | `review-security` skill |
| [Test Specialist](test-specialist.agent.md) | Write/improve tests, check coverage | `AGENTS.md` → `copilot-instructions.md` → `testing.instructions.md` | `add-test` skill |
| [Chaining Engine Reviewer](chaining-engine-reviewer.agent.md) | Audit chaining engine: steps, conditions, queues, state, scope, timeout | `AGENTS.md` → `chaining-engine.instructions.md` | `review-chaining-engine` skill |
| [Docs Reviewer](docs-reviewer.agent.md) | Detect code changes that leave a technical page of `docs/` out of date | `AGENTS.md` → `copilot-instructions.md` | `review-docs` skill |
| [Task Splitter](task-splitter.agent.md) | Turn user stories and tech design into an epic and independent sub-tasks on GitHub, through a dry-run script | `AGENTS.md` → `.github/LABELS.md` | `split-tasks` skill |

## When to Use Which Agent

| Situation | Agent |
|---|---|
| Every PR (first pass) | **Code Reviewer** (delegates to specialists as needed) |
| PR touches `io.openaev.api/**`, DTOs, Swagger/OpenAPI annotations | **API Reviewer** |
| PR touches `openaev-api/src/main/java/io/openaev/migration/**` | **Migration Reviewer** |
| PR touches `@AccessControl`, `@Filter`, `Capability`, `Permission`, native `@Query` | **Security Reviewer** |
| PR touches entity collections, `@Fetch`, `@Transactional`, new endpoints, `findAll` | **Performance Reviewer** |
| PR touches tenant-scoped entities, migrations with `tenant_id`, `TxCtx` | **Multi-Tenancy Reviewer** |
| PR touches frontend (`.tsx`, `.ts`, forms, components, design system) | **Frontend Reviewer** |
| PR adds a new feature without tests, or coverage is below threshold | **Test Specialist** |
| PR touches chaining (steps, conditions, workflows, queues, scope, WorkflowState) | **Chaining Engine Reviewer** |
| PR changes a mechanism documented in `docs/` (tenant isolation, attack path, injector or collector contract, translations, REST API, bulk snapshot export) | **Docs Reviewer** |
| A feature's user stories and tech design are ready, before development | **Task Splitter** |
| Critical PR (new entities, migrations, auth changes) | **Code Reviewer** + all relevant specialists |

### Composition Rules

- **Code Reviewer** is the entry point — it runs first and delegates to specialists
- Specialists are **independent** — each focuses on its domain only
- For critical PRs: Code Reviewer explicitly lists which specialists should run
- The Test Specialist does NOT review existing code — it only creates/improves tests
- **Scope before code**: for cross-layer tasks (entity + migration + service + controller + frontend), present a scope summary listing every file to create or modify, then wait for maintainer confirmation before generating code
- Human reviewers handle architecture decisions, naming, and business logic
