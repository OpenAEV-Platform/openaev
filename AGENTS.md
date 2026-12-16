# AGENTS.md

> **Quick reference index.** For full conventions, read [.github/copilot-instructions.md](.github/copilot-instructions.md).

## What is OpenAEV?

OpenAEV — Breach & Attack Simulation platform. Multi-tenant SaaS (**multi-tenancy is actively being developed** — not all entities are tenant-scoped yet).
Java / Spring Boot / React / TypeScript / PostgreSQL. See `pom.xml` and `package.json` for exact versions.

## Modules

| Module | Role | Status |
|---|---|---|
| `openaev-model/` | JPA entities, repositories | Active |
| `openaev-framework/` | Shared abstractions | ⚠️ Deprecated ([details](/.github/copilot-instructions.md#architecture)) |
| `openaev-api/` | REST API, services, migrations | Active |
| `openaev-front/` | React SPA (Redux, CASL, Filigran Design System, MUI, Zod) | Active |

## Key Commands

```bash
mvn clean install -DskipTests -Pdev   # Build backend
mvn spotless:apply                     # Format Java
mvn test                               # Tests (needs Docker services)
cd openaev-front && yarn build         # Build frontend
yarn lint && yarn check-ts             # Lint + type-check
yarn depcruise                         # Import cycles + dependency rules
yarn knip --dependencies               # Unused or undeclared dependencies
yarn test:eslint-rules                 # Tests of the local ESLint rules (packages/eslint-plugin-custom-rules)
yarn generate-types-from-api           # Sync API types
```

## Before Starting a Task

The team is actively working on parts of the codebase. Before writing any code, check that the task is not
already taken and does not collide with ongoing work. GitHub is the source of truth: do not rely on memory,
and do not expect a list of ongoing work in this file.

1. **Issue** — every PR is linked to an issue (see [Opening a Pull Request](#opening-a-pull-request)).
   Check that the linked issue is open and not assigned to someone else:
   `gh issue view <number> --repo OpenAEV-Platform/openaev`. Skip this check when the user says the issue is
   in a private repository.
2. **Ongoing refactors** — list the open issues and epics labeled `refactoring-in-progress`, and read their
   description to see which modules or paths they cover:
   `gh issue list --repo OpenAEV-Platform/openaev --label "refactoring-in-progress" --state open`
   When the task touches one of them, the design described in that issue and its sub-issues takes priority over
   the task and over the current code: build on the new model, never on the one being replaced.
3. **Open pull requests** — look for open PRs, drafts included, that reference the same issue or touch the
   same area. Searching by issue number is the surest way to find a duplicate:
   ```bash
   gh pr list --repo OpenAEV-Platform/openaev --state open --search "<issue number>"
   gh pr list --repo OpenAEV-Platform/openaev --state open --search "<keyword>"
   ```

If `gh` is not installed or not authenticated, open the same lists in a browser:
[refactors in progress](https://github.com/OpenAEV-Platform/openaev/issues?q=is%3Aissue+is%3Aopen+label%3Arefactoring-in-progress)
and [open pull requests](https://github.com/OpenAEV-Platform/openaev/pulls).

**Stop and tell the user, with links, before generating code** when the issue is assigned to someone else, when
the task touches an area covered by a `refactoring-in-progress` issue, or when an open PR already covers it. Let
the user coordinate with the maintainers on the issue; never work around it.

> **Maintainers**: when you start a refactor that contributors should not touch, add the `refactoring-in-progress`
> label to its issue or epic and list the affected modules or paths in its description. Remove the label when the
> refactor is merged. When other pull requests keep changing the same code, also add a temporary instruction file
> scoped to those paths, as `findings-refactoring.instructions.md` does: the automatic Copilot review reads it on
> every pull request that touches them, which it does not do with this file.

## Where to find conventions

Do NOT look for conventions here — they live in dedicated instruction files, activated automatically based on the files you touch
(Copilot reads their `applyTo`; Claude Code reads the `CLAUDE.md` of each folder, which imports them).

| Domain | File | Applies to |
|---|---|---|
| **Backend** (entities, services, DTOs, API) | [backend.instructions.md](.github/instructions/backend.instructions.md) | Java in `openaev-api`, `openaev-model`, `openaev-framework` |
| **API** (controllers, DTOs, pagination, OpenAPI) | [api.instructions.md](.github/instructions/api.instructions.md) | `io/openaev/api/**`, `io/openaev/rest/**` |
| **Frontend** (components, design system, hooks, folders) | [frontend.instructions.md](.github/instructions/frontend.instructions.md) | `openaev-front/**` (`.ts`, `.tsx`, `.js`, `.jsx`) |
| **Database** (schema, indexes, migrations) | [database.instructions.md](.github/instructions/database.instructions.md) | `**/model/**`, `**/repository/**`, `**/migration/**`, `application.sql` |
| **Migration** (Flyway Java migrations) | [migration.instructions.md](.github/instructions/migration.instructions.md) | `io/openaev/migration/**` |
| **Security** (auth, RBAC, tenant isolation) | [security.instructions.md](.github/instructions/security.instructions.md) | Java in `openaev-api`, `openaev-model`; TS in `openaev-front/src` |
| **Performance** (queries, caching, patterns) | [performance.instructions.md](.github/instructions/performance.instructions.md) | Java in `openaev-api`, `openaev-model` |
| **ORM** (write correctness, native-query justification, test methodology) | [orm.instructions.md](.github/instructions/orm.instructions.md) | Java in `openaev-api`, `openaev-model`, `openaev-api` `*Test.java` |
| **Multi-Tenancy** (isolation, filters, context) | [multi-tenancy.instructions.md](.github/instructions/multi-tenancy.instructions.md) | Java in `openaev-api`, `openaev-model`, `**/migration/**` |
| **Testing** (unit, integration, coverage) | [testing.instructions.md](.github/instructions/testing.instructions.md) | `*Test*.java`, `**/test/**`, `*.test.*`, `*.spec.*`, `tests_e2e/**` |
| **CI** (workflows, composite actions, template injection) | [ci.instructions.md](.github/instructions/ci.instructions.md) | `.github/workflows/**`, `.github/actions/**` |
| **Code Style** (comments, back and front) | [code-style.instructions.md](.github/instructions/code-style.instructions.md) | All files |
| **Code Review** (review checklist) | [code-review.instructions.md](.github/instructions/code-review.instructions.md) | All files |
| **Chaining Engine** (steps, conditions, queues, state, workflows) | [chaining-engine.instructions.md](.github/instructions/chaining-engine.instructions.md) | `**/chaining/**`, `QueueChainingJob`, `WorkflowTimeoutJob`, workflow entities and repositories |
| **Findings Refactoring** (temporary: target model of epic #7848, what is being removed) | [findings-refactoring.instructions.md](.github/instructions/findings-refactoring.instructions.md) | `**/finding/**`, `**/findings/**`, `Finding*` entities, repositories and migrations |


Report a gap by opening a *Component gap* issue on the design-system
repository (label `consumer:gap`), one gap per issue.
`fds-migration/LIBRARY-FEEDBACK.md` is not a reporting channel: it is the
ledger of the workarounds the code carries (`FDS-WORKAROUND #N`). When your
change adds one, add its ledger entry and link the gap issue from it.

<!-- filigran-design-system:begin (managed by install-skills) -->
## Filigran Design System — usage

Before building or changing UI that uses `@filigran/design-system`, read and follow the
consumer skill shipped in the package. Path from the repository root:

- UI under `openaev-front/`: `openaev-front/node_modules/@filigran/design-system/skills/consumer/fds-code/SKILL.md`

The file exists once the dependencies are installed.
If it is missing, install them; do not work from memory. `node_modules` is
ignored by git, so a search may skip it: open this exact path.

Read it before adding a component, styling with tokens, migrating a MUI
element, rendering an icon, or laying out the application shell.
<!-- filigran-design-system:end -->

## Skills (step-by-step procedures)

| Skill | Use when... |
|---|---|
| [add-migration](.claude/skills/add-migration/SKILL.md) | Adding a Flyway migration with validation |
| [add-test](.claude/skills/add-test/SKILL.md) | Writing tests with coverage verification |
| [add-tenant-table](.claude/skills/add-tenant-table/SKILL.md) | Adding a table with a `tenant_id` column |
| [add-tenant-isolation-test](.claude/skills/add-test/TENANT_ISOLATION.md) | Adding tenant isolation tests to API test classes |
| [create-feature-module](.claude/skills/create-feature-module/SKILL.md) | Full feature: entity → API → frontend |
| [review-migration](.claude/skills/review-migration/SKILL.md) | Auditing Flyway migration safety and rollout risks |
| [review-code](.claude/skills/review-code/SKILL.md) | General code review of a PR or module |
| [review-frontend](.claude/skills/review-frontend/SKILL.md) | Auditing frontend patterns of a PR or module |
| [review-multi-tenancy](.claude/skills/review-multi-tenancy/SKILL.md) | Auditing tenant isolation of a PR or module |
| [review-performance](.claude/skills/review-performance/SKILL.md) | Auditing performance of a PR or module |
| [review-security](.claude/skills/review-security/SKILL.md) | Auditing security of a PR or module |
| [review-chaining-engine](.claude/skills/review-chaining-engine/SKILL.md) | Reviewing or modifying the Chaining Engine |
| [review-docs](.claude/skills/review-docs/SKILL.md) | Detecting a technical page of `docs/` that a PR leaves out of date |
| [split-tasks](.claude/skills/split-tasks/SKILL.md) | Splitting a feature's user stories and tech design into GitHub issues |

## Specialized Agents

| Agent | Role | Reads | Follows |
|---|---|---|---|
| [Code Reviewer](.github/agents/code-reviewer.agent.md) | General-purpose review: architecture, conventions, readability, delegation | `AGENTS.md` → `copilot-instructions.md` → `code-review.instructions.md` | `review-code` skill |
| [API Reviewer](.github/agents/api-reviewer.agent.md) | Audit API layer: controllers, DTO contracts, Swagger, compatibility | `AGENTS.md` → `copilot-instructions.md` → `api.instructions.md` | n/a |
| [Frontend Reviewer](.github/agents/frontend-reviewer.agent.md) | Audit component patterns, design system adoption, forms, MUI, i18n, permissions | `AGENTS.md` → `copilot-instructions.md` → `frontend.instructions.md` | `review-frontend` skill |
| [Migration Reviewer](.github/agents/migration-reviewer.agent.md) | Audit Flyway migration safety, idempotency, tenant isolation, rollout risk | `AGENTS.md` → `copilot-instructions.md` → `migration.instructions.md` | `review-migration` skill |
| [Multi-Tenancy Reviewer](.github/agents/multi-tenancy-reviewer.agent.md) | Audit tenant isolation, cross-tenant leaks, filter bypasses, migration safety | `AGENTS.md` → `copilot-instructions.md` → `multi-tenancy.instructions.md` | `review-multi-tenancy` skill |
| [Performance Reviewer](.github/agents/performance-reviewer.agent.md) | Audit N+1, lazy loading, query efficiency, pagination | `AGENTS.md` → `copilot-instructions.md` → `performance.instructions.md` | `review-performance` skill |
| [ORM Reviewer](.github/agents/orm-reviewer.agent.md) | Audit ORM doctrine: write correctness (listener chain), native-query justification, composite keys, test methodology | `AGENTS.md` → `copilot-instructions.md` → `orm.instructions.md` | n/a |
| [Security Reviewer](.github/agents/security-reviewer.agent.md) | Audit auth, RBAC, data exposure, secrets | `AGENTS.md` → `copilot-instructions.md` → `security.instructions.md` | `review-security` skill |
| [Test Specialist](.github/agents/test-specialist.agent.md) | Write/improve tests, check coverage | `AGENTS.md` → `copilot-instructions.md` → `testing.instructions.md` | `add-test` skill |
| [Chaining Engine Reviewer](.github/agents/chaining-engine-reviewer.agent.md) | Audit chaining engine: steps, conditions, queues, state, scope, timeout | `AGENTS.md` → `chaining-engine.instructions.md` | `review-chaining-engine` skill |
| [Docs Reviewer](.github/agents/docs-reviewer.agent.md) | Detect code changes that leave a technical page of `docs/` out of date | `AGENTS.md` → `copilot-instructions.md` | `review-docs` skill |
| [Task Splitter](.github/agents/task-splitter.agent.md) | Turn user stories and tech design into an epic and independent sub-tasks on GitHub, through a dry-run script | `AGENTS.md` → `.github/LABELS.md` | `split-tasks` skill |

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

## Shared Severity Rubric

All agents use this rubric as their base. Specialist agents may add domain-specific
severity levels (e.g. `Rollout Safety` for Migration Reviewer) but must not redefine
the base levels below.

| Severity | Criteria | Comment prefix |
|---|---|---|
| 🔴 **CRITICAL / Blocking** | Breaks build, violates architecture, data correctness issue, security vulnerability | `issue (blocking):` — PR must not merge |
| 🟠 **HIGH / Should fix** | Convention violation, missing error handling, code smell | `issue (blocking):` — must fix before merge |
| 🟡 **MEDIUM / Suggestion** | Readability improvement, minor refactor opportunity | `suggestion (non-blocking):` — should fix |
| 🟢 **LOW / Nitpick** | Style preference, naming alternative | `nitpick (non-blocking):` — nice to have |
| 👏 **Praise** | Particularly clean code, good pattern usage, thorough tests | `praise:` |

> **Important**: Include at least one 👏 praise per review. Reviews that only criticize damage team morale.

## Shared Exceptions (What NOT to Flag)

These apply to **all agents**. Do not flag these — they are intentional patterns.

- `skipRBAC = true` with an explanatory comment → intentional, not a bypass
- `@JsonIgnore` on JPA entity relations → correct pattern (never on Output DTOs)
- Platform-level entities (`User`, `Tenant`) without `@Filter` → correct by design
- Dual-scope entities (`Settings`, `User`, `Role`, `Group`) without `@Filter` → correct by design
- `FetchType.EAGER` on `capabilities` / `permissions` collections → intentional for RBAC performance
- Migration using default tenant UUID `2cffad3a-0001-4078-b0e2-ef74274022c3` → standard seed data
- Test files using hardcoded credentials for mock setup → test-only context
- Legacy `io.openaev.rest` controllers passing tenant to services → acceptable (legacy package)

## ADRs (Architecture Decision Records)

ADRs live in `adr/` as `ADR-NNN-<kebab-case-slug>.md`, numbered in sequence. The number is never picked by
hand:

- **Create** an ADR with `adr/scripts/new-adr.sh "<title>"`, after rebasing on `main`: it takes the number
  after the highest ADR on disk, copies `adr/ADR-000-template.md` and prints the new file. Never guess, type
  or "fix up" the number yourself.
- **Never renumber a merged ADR**: its number is cited in issues, commits and other repositories.
- **When the 🔢 ADR Numbering CI job fails** because another pull request merged that number first: rebase
  on `main`, then run `adr/scripts/new-adr.sh --renumber adr/<the-file>.md`. It renames the file and its
  `# ADR-NNN:` title, and rewrites every reference to the old file name. Update any mention of the bare old
  number (`git grep -nw ADR-NNN`) by hand, then push: the job turns green.
- **Before merging** a pull request that adds an ADR, update it with `main` ("Update branch") if `main`
  moved since its last CI run: a green check from before another ADR merged does not see that ADR.
- **Before opening or updating a pull request** that touches `adr/` or references an ADR, run
  `adr/scripts/validate-adrs.sh` and fix every ❌.
- **Keep an ADR short**: the decision and its "because", each option with its pros and cons. Checks,
  thresholds and field lists go in the RFC or the code, not in the ADR.
- The scripts run in bash on macOS, Linux and Windows (Git Bash or WSL; from PowerShell, prefix them with
  `bash`).

## Build, Test & CI

### Requirements

- Java: the version in `pom.xml` (`maven-compiler-plugin`); `release version XX not supported` means a wrong JDK.
- Node.js: the `engines` field of `openaev-front/package.json`.
- Services for tests: PostgreSQL, RustFS, Elasticsearch/OpenSearch, RabbitMQ.
- The frontend builds first: the backend copies its build from `builder/prod/build/`.

### Environment Setup

1. **Start services**:
  `cd openaev-dev && if command -v podman >/dev/null 2>&1; then podman compose up -d openaev-dev-pgsql openaev-dev-rustfs openaev-dev-elasticsearch openaev-dev-rabbitmq; elif command -v docker >/dev/null 2>&1; then docker compose up -d openaev-dev-pgsql openaev-dev-rustfs openaev-dev-elasticsearch openaev-dev-rabbitmq; else echo "Neither podman nor docker is installed." >&2; exit 1; fi`
2. **Build frontend**: `cd openaev-front && yarn install && yarn build` (~4min)
3. **Build backend**: `cd .. && mvn clean install -DskipTests -Pdev`

### Testing

**Backend**: `mvn test -Dopenaev.failclosed.detector=on -Dopenaev.writeattr.detector=on` (requires services running; on GitHub Actions a test class fails when either flag is missing), at least 80% of the backend lines a PR changes covered
**Frontend**: `yarn test` (Vitest), `yarn test:e2e` (Playwright, requires app running)
**Coverage check**: after `mvn test`, `python3 .github/scripts/check-patch-coverage.py --report openaev-api/target/site/jacoco/jacoco.xml --base origin/main --fail-under 80` (same counting as CI and Codecov: a line where only some branches ran is not covered)

**Coverage enforcement**: a PR must cover at least 80% of the backend lines it changes and must not drop backend line coverage by more than 0.1 point (`coverage-backend-gate` job in CI, blocking). Java migrations (`io/openaev/migration`) are left out of both rules. A change that cannot be tested waives both rules with a `Coverage exempt: <why>` line in the PR description; agents never add that line themselves, only the PR author does.

### Continuous Integration

CI runs on GitHub Actions (see `.github/workflows/` and `.github/ci-pipeline-schema.md`):

- **core-ci.yml**: primary pipeline: `mvn spotless:check`, build, API tests and the backend coverage rules (blocking); frontend `yarn install/build/check-ts/lint/test:eslint-rules/depcruise/knip/i18n-checker/test`; Playwright E2E; `yarn generate-types-from-api` check; Aikido image scan
- **nightly-ci.yml**: nightly extended test suite
- **deploy-feature-branch.yml**: feature branch build for staging deploys
- **docker-layer-cache.yml**, **snyk-rolling-image-scan.yml**: scheduled image cache and image scan
- **CodeQL**: GitHub default setup (no workflow file) on `main`, on pull requests and weekly
- **openaev-validate-pr-title.yml**: Conventional Commits validation

### Common Issues

- **Spotless**: run `mvn spotless:apply`; pre-existing errors in `DetectionRemediationApiTest.java` and `InjectExpectationUtils.java` (`case null, default` syntax) can be ignored unless you touch them.
- **Service errors**: check that the services are running; CI waits 60s for readiness.
- **Frontend memory**: `NODE_OPTIONS=--max_old_space_size=8192` for frontend tests.
- **API types**: after an API change, run `yarn generate-types-from-api` in `openaev-front`.

### Pre-PR Checklist

1. **Formatting**: `mvn spotless:check` (or via Docker: `docker run --rm -v $(pwd):/app -w /app maven:3.9-eclipse-temurin-21-noble mvn spotless:check`)
2. **Compile**: `mvn compile -DskipTests`
3. **Frontend** (if changed): `cd openaev-front && yarn check-ts && yarn lint && yarn depcruise && yarn knip --dependencies`
4. **Title and description**: see [Opening a Pull Request](#opening-a-pull-request).

### Working Rules

1. **Follow existing patterns**: before creating anything, search for a similar file and replicate its structure.
2. **Trust these instructions**: only search for information if they are incomplete or incorrect.
3. **Pre-existing issues**: don't fix unrelated linting or build issues unless they block your task.
4. **Scope confirmation**: for multi-file or cross-layer changes (entity + migration + service + controller + frontend), state which files you plan to modify and why, then wait for confirmation before writing code.

## Opening a Pull Request

Before opening it, reread the whole diff once and simplify:

- remove any check the query or the model already guarantees;
- filter in the query (tenant first), not in Java after loading;
- no map or nested loop for what the object already carries;
- comments: see [code-style.instructions.md](.github/instructions/code-style.instructions.md#comments).

> **The PR description MUST follow [`.github/PULL_REQUEST_TEMPLATE.md`](.github/PULL_REQUEST_TEMPLATE.md).**
> Read the template before writing the body — never invent your own headings.

Sections, verbatim (`###` level, exact wording) and in this order:

| Section | Content |
|---|---|
| `### Proposed changes` | One bullet per file or logical group, with the *why*, not a diff paraphrase |
| `### Testing Instructions` | Numbered, reproducible steps, with the services to start and the commands run |
| `### Related issues` | See below |
| `### Checklist` | Every line reproduced, unchecked |
| `### Further comments` | Design rationale, alternatives considered, out-of-scope items. Omit only for trivial PRs |

- `Related issues` is mandatory for public issues. Use `* N/A` when the related issue is in a private repository. — every PR is linked to an issue: `* Closes #1234` when the PR finishes it
  (closed at merge), `* Related #1234` when the PR is one step of it (sub-task, epic, `feature-flag` issue before
  the flag is removed).
- Keep all checklist lines **unchecked** — never tick a box, the human author does that.
- Drop the template's HTML comments from the final body.
- Title follows Conventional Commits and ends with the issue reference, unless the related issue is in a private repository.
- Never expose a private issue reference in a public PR. Link the public PR from the private issue instead.
- Agents use the private-issue exception (`* N/A`, no `(#issue)` in the title) only when the user explicitly says the related issue is in a private repository. Never assume it, and never use it because no issue is known: ask the user for the issue instead. If the user says there is no issue, do not work around the checks: no `* N/A`, no invented or unrelated issue number, no placeholder. Leave `### Related issues` empty, keep `(#issue)` out of the title, and let the title check fail so a maintainer sees it.

## Agent Maintenance Rule

> **Rules live only in `.github/instructions/*.md`**: the automatic Copilot review reads them, it does not run the
> agents. An `.agent.md` file or a skill holds the procedure and links to the instruction section, never a copy
> of a rule. When you modify an instruction file, check the corresponding agent below in the same PR and remove
> any copy that now differs.

The mapping is:
| Instruction file | Agent to update |
|---|---|
| `backend.instructions.md` | `code-reviewer.agent.md` |
| `frontend.instructions.md` | `frontend-reviewer.agent.md` |
| `database.instructions.md` | `migration-reviewer.agent.md` |
| `security.instructions.md` | `security-reviewer.agent.md` |
| `performance.instructions.md` | `performance-reviewer.agent.md` |
| `orm.instructions.md` | `orm-reviewer.agent.md` |
| `multi-tenancy.instructions.md` | `multi-tenancy-reviewer.agent.md` |
| `migration.instructions.md` | `migration-reviewer.agent.md` |
| `testing.instructions.md` | `test-specialist.agent.md` |
| `code-review.instructions.md` | `code-reviewer.agent.md` |
| `ci.instructions.md` | `code-reviewer.agent.md` |
| `findings-refactoring.instructions.md` | `code-reviewer.agent.md` |

If no agent exists yet for a new instruction file → create one following the pattern in `migration-reviewer.agent.md`.

Claude Code ignores `applyTo`: it loads each instruction file through a one-line `@` import in the `CLAUDE.md` of the
folders it covers (e.g. `openaev-front/CLAUDE.md`). When you add an instruction file or change an `applyTo`, add or move
those imports in the same PR. Single files outside a dedicated folder go in the `paths` of a pointer rule in
`.claude/rules/` (see `chaining-engine.md`). Never copy instruction content.
Never add a file to `io/openaev/migration/` (the Migrations Guard CI job rejects it): its imports live in `openaev-api/CLAUDE.md`.
A folder with its own `AGENTS.md` (e.g. `docs/`, `fds-migration/`) also needs a `CLAUDE.md` next to it containing
`@AGENTS.md`: once a root `CLAUDE.md` exists, Claude Code no longer reads `AGENTS.md` files on its own.


<!-- filigran-conventions:start -->
## Commit, PR & issue conventions

All commits, pull requests and issues in this repository follow the
[Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/)
specification. Pull request titles include a GitHub issue reference unless the
related issue is in a private repository:

```
type(scope?)!?: description (#issue)
```

- Types: `feat`, `fix`, `chore`, `docs`, `style`, `refactor`, `perf`, `test`,
  `build`, `ci`, `revert`.
- The description starts with a lowercase letter and has no trailing period;
  preserve acronyms and proper nouns.
- The old `[backend]` / `[frontend]` bracket prefixes are discontinued — use a
  Conventional Commits scope instead.
- Pull request titles **must** end with the related issue reference, e.g.
  `(#1234)`, and every pull request must be linked to an issue. Pull requests
  tracked by an issue in a private repository are exempt: do not expose the
  private issue reference in the public pull request, and link the public pull
  request from the private issue instead.
- Sign your commits.

When generating commit messages, PR titles or issue titles, always follow this
convention. See [`.github/LABELS.md`](.github/LABELS.md) for the full title and
label taxonomy.
<!-- filigran-conventions:end -->


<!-- filigran-model-policy:start -->
## GitHub Copilot model usage

To keep token consumption under control, pick the model that matches the task:

- **Opus 4.6** — reserve for complex work: deep reasoning, large refactors,
  architecture design, tricky debugging. It is significantly more
  token-expensive, so it is not the daily driver.
- **Sonnet / Gemini / GPT** — default for everyday tasks: autocomplete, small
  fixes, quick questions, code explanations.

We have a limited token budget — being mindful of the model you pick makes a
real difference at scale. Think of Opus as a specialist you call in when you
really need it.
<!-- filigran-model-policy:end -->
