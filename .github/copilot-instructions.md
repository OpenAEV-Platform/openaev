# OpenAEV Copilot Instructions

## Repository Overview

**OpenAEV** is an open source platform for planning, scheduling, and conducting cyber adversary simulation campaigns and
tests. It helps organizations identify security gaps through simulations, training, and exercises from technical to
strategic levels.

### Architecture

- **Backend**: Spring Boot (Java), PostgreSQL, Elasticsearch/OpenSearch, Silo (S3 object storage), RabbitMQ
- **Frontend**: React, TypeScript, Vite, Filigran Design System (`@filigran/design-system`), Material-UI (legacy, being replaced)
- **Multi-module Maven project** with 3 modules: `openaev-model`, `openaev-framework`, `openaev-api`
- ⚠️ **`openaev-framework` is deprecated** — it will be removed. **Never add new code to `openaev-framework`**. Place
  new utilities in `openaev-api` or `openaev-model` instead.

> For exact framework/library versions, read `pom.xml` (backend) and `openaev-front/package.json` (frontend).

## Critical Build Requirements

### Java Version Requirement

The project requires the Java version configured in `pom.xml` (`maven-compiler-plugin` source/target).
Building with an older version will fail with: `release version XX not supported`.

### Node.js Version Requirement

The minimum Node.js version is specified in `openaev-front/package.json` (`engines` field).

## Build & Development Workflow

### Environment Setup

**ALWAYS follow this sequence:**

1. **Start services**:
  `cd openaev-dev && if command -v podman >/dev/null 2>&1; then podman compose up -d openaev-dev-pgsql openaev-dev-minio openaev-dev-elasticsearch openaev-dev-rabbitmq; elif command -v docker >/dev/null 2>&1; then docker compose up -d openaev-dev-pgsql openaev-dev-minio openaev-dev-elasticsearch openaev-dev-rabbitmq; else echo "Neither podman nor docker is installed." >&2; exit 1; fi`
2. **Build frontend**: `cd openaev-front && yarn install && yarn build` (~4min)
3. **Build backend**: `cd .. && mvn clean install -DskipTests -Pdev`. The `openaev-api` build also runs the docs check (`docs-check` goal, see [backend › Documentation Links](instructions/backend.instructions.md#documentation-links)): it builds the docs and fails the build on any problem the check reports, and only warns when it cannot run (no usable Python). It needs Python, at least the version in `docs/.python-version`, with its `venv` module (`python3-venv` on Debian/Ubuntu), found as [docs/README.md](../docs/README.md#which-python-runs-the-docs-toolchain) explains or chosen with `OPENAEV_DOCS_PYTHON` / `-Dopenaev.docs.python`. `-Dopenaev.docs.check.skip=true` skips it, and it skips itself in CI, where the Docs Check job is the gate

### Linting & Formatting

**Backend**: `mvn spotless:check` / `mvn spotless:apply` (Google Java Format)
**Frontend**: `yarn lint` (~60s), `yarn check-ts`, `yarn depcruise` (import cycles, dependency rules), `yarn knip --dependencies` (unused or undeclared dependencies), `yarn i18n-checker`, `yarn test:eslint-rules` (when changing `packages/eslint-plugin-custom-rules`), `yarn check-docs-links` (docs check, needs at least the Python version in `docs/.python-version` and fails when it cannot run)
**Known Issue**: Pre-existing Spotless errors in `DetectionRemediationApiTest.java` and `InjectExpectationUtils.java` -
ignore unless your changes touch these.

### Testing

**Backend**: `mvn test -Dopenaev.failclosed.detector=on -Dopenaev.writeattr.detector=on` (requires services running; on GitHub Actions a test class fails when either flag is missing), at least 80% of the backend lines a PR changes covered
**Frontend**: `yarn test` (Vitest), `yarn test:e2e` (Playwright, requires app running)
**Coverage check**: after `mvn test`, `python3 .github/scripts/check-patch-coverage.py --report openaev-api/target/site/jacoco/jacoco.xml --base origin/main --fail-under 80` (same counting as CI and Codecov: a line where only some branches ran is not covered)

## Continuous Integration

CI runs on GitHub Actions (see `.github/workflows/`):

1. **API Tests**: `mvn spotless:check`, `mvn clean install -DskipTests`, tests, then the backend coverage rules on the changed lines and on the whole backend (blocking)
2. **Frontend Tests**: `yarn install/build/check-ts/lint/test:eslint-rules/depcruise/knip/i18n-checker/test`
3. **E2E Tests**: Full app test with Playwright
4. **Type Check**: `yarn generate-types-from-api` verification

**Services**: PostgreSQL, Silo, Elasticsearch, RabbitMQ (see workflow files for exact versions)

### Key Workflows

- **core-ci.yml**: Primary CI pipeline (backend + frontend + e2e)
- **nightly-ci.yml**: Nightly extended test suite
- **deploy-feature-branch.yml**: Feature branch build for staging deploys (promoted from the release repository)
- **codeql.yml**: Security scanning (weekly + main push)
- **docker-layer-cache.yml**: Weekday (05:17, 09:17, 13:17 and 17:17 UTC) and manual refresh of the buildx layer cache that Core CI pull requests restore for the standard amd64 image. Pushes to `main` build that image without the cache
- **snyk-rolling-image-scan.yml**: Daily (03:30 UTC) and manual Snyk scan of the published `openaev/platform` images. High and critical findings are uploaded as job artifacts, kept for the repository's artifact retention (7 days). Findings do not fail the run, a scanner error does. Aikido scans the published images on its own, as a public image
- **Aikido image scan** (`.github/actions/aikido-image-scan`): Core CI runs it with Aikido's gates on the images it builds, on `main` and on every pull request: a high or critical issue that Aikido counts (open on `main`, added by a pull request, not ignored in Aikido) is listed in the job summary and the `aikido-image-scan` artifact without failing the job; a scan or report that cannot be produced fails the job and the Pipeline Gate (see `.github/ci-pipeline-schema.md`)
- **openaev-validate-pr-title.yml**: Conventional Commits validation

## Project Structure

See the domain-specific instruction files in `.github/instructions/` for detailed package structure, layering rules, and conventions. The "Code Conventions" table below links each domain to its instruction file.

## Common Issues & Workarounds

**Java Version**: Need Java 21 - error `release version 21 not supported` means wrong version
**Spotless Errors**: Run `mvn spotless:apply`; known issues in test files with `case null, default` syntax
**Frontend Missing**: Backend needs frontend built first (copies from `builder/prod/build/`)
**Service Errors**: Ensure Docker services running; CI waits 60s for readiness
**Memory**: Use `NODE_OPTIONS=--max_old_space_size=8192` for frontend tests
**Python not found / `python3-venv` missing**: The `openaev-api` build warns that the docs check did not run, and `yarn check-docs-links` fails. Install [Python](https://www.python.org/downloads/), at least the version in `docs/.python-version`, with `venv` (`sudo apt install python3-venv` on Debian/Ubuntu), point `OPENAEV_DOCS_PYTHON` / `-Dopenaev.docs.python` to it when it is not found (see [docs/README.md](../docs/README.md#which-python-runs-the-docs-toolchain)), or add `-Dopenaev.docs.check.skip=true`
**Could not find goal 'docs-check'**: `~/.m2` holds an older build of `openaev-maven-plugin` with the same version — run `mvn -pl openaev-maven-plugin install` once (or a full `mvn install -DskipTests`)

## Pre-PR Checklist

Before creating a pull request, validate locally:

1. **Formatting**: `mvn spotless:check` (or via Docker: `docker run --rm -v $(pwd):/app -w /app maven:3.9-eclipse-temurin-21-noble mvn spotless:check`)
2. **PR title**: Must match `type(scope?): description (#issue)` — no `[context]` prefix. Omit `(#issue)` and use `* N/A` under `### Related issues` when the related issue is in a private repository. The title validation workflow recognizes this exception; titles with extra prefixes (e.g. `[backend]`) will be rejected.
3. **Compile**: `mvn compile -DskipTests` (or via Docker, where the Maven image has no Python: the docs check only warns, `-Dopenaev.docs.check.skip=true` skips it)
4. **Frontend** (if changed): `cd openaev-front && yarn check-ts && yarn lint && yarn depcruise && yarn knip --dependencies`
5. **PR description**: Must follow [`.github/PULL_REQUEST_TEMPLATE.md`](/.github/PULL_REQUEST_TEMPLATE.md) — see [PR description format](#pr-description-format).

## Code Conventions

Conventions are defined in dedicated instruction files that activate automatically when you work on matching files:

| Domain                               | File                                                                                      |
|--------------------------------------|-------------------------------------------------------------------------------------------|
| Backend (Java/Spring/Hibernate)      | [backend.instructions.md](.github/instructions/backend.instructions.md)                   |
| API Layer (controllers/DTOs/swagger) | [api.instructions.md](.github/instructions/api.instructions.md)                           |
| Frontend (React/TS/Design System)    | [frontend.instructions.md](.github/instructions/frontend.instructions.md)                 |
| Database (schema/migrations/tenancy) | [database.instructions.md](.github/instructions/database.instructions.md)                 |
| Migrations (Flyway/Java-based)       | [migration.instructions.md](.github/instructions/migration.instructions.md)               |
| Multi-Tenancy (isolation/filters)    | [multi-tenancy.instructions.md](.github/instructions/multi-tenancy.instructions.md)       |
| Tests (integration/unit/fixtures)    | [testing.instructions.md](.github/instructions/testing.instructions.md)                   |
| Security (RBAC/@AccessControl)       | [security.instructions.md](.github/instructions/security.instructions.md)                 |
| Performance (N+1/pagination/fetch)   | [performance.instructions.md](.github/instructions/performance.instructions.md)           |
| ORM (write correctness/native/tests) | [orm.instructions.md](.github/instructions/orm.instructions.md)                           |
| CI (workflows/composite actions)     | [ci.instructions.md](.github/instructions/ci.instructions.md)                             |
| Code Review                          | [code-review.instructions.md](.github/instructions/code-review.instructions.md)           |

### Available Agents

| Agent                    | Description                                                              |
|--------------------------|--------------------------------------------------------------------------|
| `code-reviewer`          | General-purpose reviewer: architecture, conventions, readability, delegation |
| `security-reviewer`      | Reviews code for RBAC, tenant isolation, data exposure, auth bypasses    |
| `performance-reviewer`   | Reviews code for N+1, fetch strategy, pagination, indexing, memory      |
| `orm-reviewer`           | Reviews ORM doctrine: write correctness (listener chain), native-query justification, composite keys, test methodology |
| `multi-tenancy-reviewer` | Reviews code for tenant isolation, cross-tenant leaks, filter bypasses |
| `frontend-reviewer`      | Reviews frontend for component patterns, design system, forms, permissions, i18n |
| `test-specialist`        | Creates and maintains tests following project patterns                   |

## PR & Review Conventions

### PR description format

**Every pull request description MUST follow [`.github/PULL_REQUEST_TEMPLATE.md`](.github/PULL_REQUEST_TEMPLATE.md).**
When you open a PR (via `gh pr create`, the `create_pull_request` tool, or the UI), read that
template first and reproduce its structure — do not invent your own headings.

Required sections, in this order:

| Section | Content |
|---|---|
| `### Proposed changes` | Bullet list of what changed, one bullet per file or logical group, with the *why* — not a diff paraphrase |
| `### Testing Instructions` | Numbered, reproducible steps + environment/config notes (services to start, commands run) |
| `### Related issues` | Mandatory for public issues; use `* N/A` when the related issue is in a private repository, every PR must be linked to an issue: `* Closes #ISSUE-NUMBER` when the PR finishes it (closed at merge), `* Related #ISSUE-NUMBER` when the PR is one step of it (sub-task, epic, `feature-flag` issue before the flag is removed) |
| `### Checklist` | Reproduce every line unchecked (`[ ]`); never delete a line and never tick a box — the human author does that |
| `### Further comments` | Design rationale, alternatives considered, explicit out-of-scope items. Omit only for trivial PRs |

Rules:

- Keep the section headings verbatim (`###` level, exact wording) — tooling and reviewers rely on them.
- Drop the HTML comments from the template in the final description; keep the checklist items themselves.
- **Never tick a checklist item.** Leave every box as `[ ]` — ticking them is the human author's responsibility, after their own review.
- The PR title still follows Conventional Commits and ends with the issue reference: `type(scope?): description (#issue)`.
- When the related issue is in a private repository, omit its reference from the PR title and description, use `* N/A` under `### Related issues`, and link the public PR from the private issue instead.
- Agents use the private-issue exception (`* N/A`, no `(#issue)` in the title) only when the user explicitly says the related issue is in a private repository. Never assume it, and never use it because no issue is known: ask the user for the issue instead. If the user says there is no issue, do not work around the checks: no `* N/A`, no invented or unrelated issue number, no placeholder. Leave `### Related issues` empty, keep `(#issue)` out of the title, and let the title check fail so a maintainer sees it.

### Conventional Comments (for code reviews)

Format: `<label>[decorations]: <subject>`

Labels: `praise:`, `nitpick:`, `suggestion:`, `issue:`, `todo:`, `question:`, `thought:`, `chore:`, `note:`, `typo:`

Decorations: `(non-blocking)`, `(blocking)`, `(if-minor)`

Examples:

- `suggestion (non-blocking): prefer functional approach for immutability`
- `todo (blocking): remove debug comments before merging`
- `praise: nice improvement 🤩`

## Important Notes

1. **Follow existing patterns** — before creating anything, search for a similar file and replicate its structure.
2. **Trust these instructions**: Only search for information if instructions are incomplete or incorrect.
3. **Pre-existing issues**: Don't fix unrelated linting/build issues unless they block your task.
4. **Frontend must build first**: The backend copies frontend build artifacts.
5. **Services required**: PostgreSQL, Silo, Elasticsearch/OpenSearch, and RabbitMQ must be running for tests.
6. **Java 21 is mandatory**: The project will not compile with earlier versions.
7. **Node.js version**: Check `openaev-front/package.json` engines field for the minimum required version.
8. **API types**: After API changes, run `yarn generate-types-from-api` in frontend to update TypeScript types.
9. **Coverage enforcement**: a PR must cover at least 80% of the backend lines it changes and must not drop backend line coverage by more than 0.1 point (`coverage-backend-gate` job in CI, blocking). Java migrations (`io/openaev/migration`) are left out of both rules. A change that cannot be tested waives both rules with a `Coverage exempt: <why>` line in the PR description; agents never add that line themselves, only the PR author does.
10. **Scope confirmation**: For multi-file or cross-layer changes (entity + migration + service + controller + frontend), state which files you plan to modify and why, then wait for confirmation before writing code.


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
