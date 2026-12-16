---
applyTo: "**/*"
excludeAgent: "code-review"
description: "Workflow for coding agents: build, tests, CI, skills, agents, ADRs, pull requests"
---

# Coding Agent Workflow

- Skills: `.claude/skills/<name>/SKILL.md`, each with a "Use when" description.
- Review agents and when to run them: `.github/agents/README.md`.
- ADR rules load when you touch `adr/`; rules for editing instruction files, agents and skills load when you touch them.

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
2. **Pre-existing issues**: don't fix unrelated linting or build issues unless they block your task.
3. **Scope confirmation**: for multi-file or cross-layer changes (entity + migration + service + controller + frontend), state which files you plan to modify and why, then wait for confirmation before writing code.

## Opening a Pull Request

Before opening it, reread the whole diff once and simplify:

- remove any check the query or the model already guarantees;
- filter in the query (tenant first), not in Java after loading;
- no map or nested loop for what the object already carries;
- comments: see [code-style.instructions.md](../../.github/instructions/code-style.instructions.md#comments).

> **The PR description MUST follow [`.github/PULL_REQUEST_TEMPLATE.md`](../../.github/PULL_REQUEST_TEMPLATE.md).**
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
