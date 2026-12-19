# OpenAEV Copilot Instructions

## Repository Overview

**OpenAEV** is an open source platform for planning, scheduling, and conducting cyber adversary simulation campaigns and
tests. It helps organizations identify security gaps through simulations, training, and exercises from technical to
strategic levels.

### Architecture

- **Backend**: Spring Boot (Java), PostgreSQL, Elasticsearch/OpenSearch, RustFS (S3 object storage), RabbitMQ
- **Frontend**: React, TypeScript, Vite, Filigran Design System (`@filigran/design-system`), Material-UI (legacy, being replaced)
- **Multi-module Maven project** with 3 modules: `openaev-model`, `openaev-framework`, `openaev-api`
- ⚠️ **`openaev-framework` is deprecated** — it will be removed. **Never add new code to `openaev-framework`**. Place
  new utilities in `openaev-api` or `openaev-model` instead.

> For exact framework/library versions, read `pom.xml` (backend) and `openaev-front/package.json` (frontend).

## Where Things Live

- Review and coding rules: `.github/instructions/*.instructions.md`, loaded by the `applyTo` of each file.
- Coding-agent workflow (build, tests, CI, skills, agents, ADRs, pull requests):
  `.github/instructions/agent-workflow.instructions.md`, hidden from code review.

## Review Conventions

### Conventional Comments (for code reviews)

Format: `<label>[decorations]: <subject>`

Labels: `praise:`, `nitpick:`, `suggestion:`, `issue:`, `todo:`, `question:`, `thought:`, `chore:`, `note:`, `typo:`

Decorations: `(non-blocking)`, `(blocking)`, `(if-minor)`

Examples:

- `suggestion (non-blocking): prefer functional approach for immutability`
- `todo (blocking): remove debug comments before merging`
- `praise: nice improvement 🤩`

## Important Notes

1. **Follow existing patterns**: new code repeats the structure of a similar existing file.
2. **Never add code to `openaev-framework`** (deprecated, see [Architecture](#architecture)).
3. **API types**: an API change regenerates `openaev-front` types with `yarn generate-types-from-api`; never write them by hand.
4. **Coverage**: a PR covers at least 80% of the backend lines it changes (`Coverage exempt: <why>` in the PR description waives it, written by the PR author only).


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
