# AGENTS.md

> **Quick reference index.** Rules live in [.github/instructions/](.github/instructions/). Build, tests, CI
> and pull requests: [agent-workflow.instructions.md](.github/instructions/agent-workflow.instructions.md).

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
mvn test -pl openaev-api -Dtest=FooApiTest -Dopenaev.failclosed.detector=on -Dopenaev.writeattr.detector=on  # One test class
cd openaev-front && yarn vitest run src/path/Foo.test.tsx   # One frontend test file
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
| **Multi-Tenancy** (isolation, filters, context) | [multi-tenancy.instructions.md](.github/instructions/multi-tenancy.instructions.md) | Java in `openaev-api` (except migrations) and `openaev-model` |
| **Testing** (unit, integration, coverage) | [testing.instructions.md](.github/instructions/testing.instructions.md) | `*Test*.java`, `**/test/**`, `*.test.*`, `*.spec.*`, `tests_e2e/**` |
| **CI** (workflows, composite actions, template injection) | [ci.instructions.md](.github/instructions/ci.instructions.md) | `.github/workflows/**`, `.github/actions/**` |
| **Code Style** (comments, back and front) | [code-style.instructions.md](.github/instructions/code-style.instructions.md) | All files |
| **Code Review** (review checklist) | [code-review.instructions.md](.github/instructions/code-review.instructions.md) | All files |
| **Agent Workflow** (build, tests, CI, PRs; hidden from code review) | [agent-workflow.instructions.md](.github/instructions/agent-workflow.instructions.md) | All files |
| **ADRs** (numbering, scripts) | [adr.instructions.md](.github/instructions/adr.instructions.md) | `adr/**` |
| **Instruction files** (where rules live, imports, agent mapping) | [instructions-maintenance.instructions.md](.github/instructions/instructions-maintenance.instructions.md) | `AGENTS.md`, `CLAUDE.md`, `.github/instructions`, `.github/agents`, `.claude` |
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
