# AI Agent Instructions: OpenAEV technical documentation

This folder holds the technical documentation of OpenAEV, for the people who work on the code. The user documentation
lives at https://filigran.io/docs/ and is generated from the code at each release: never add user pages here.

## Format

- Plain GitHub Markdown, read on GitHub or in an IDE. Nothing is built or published.
- Pages live directly in `docs/`, with their images in `docs/assets/`. ADRs, skills, instructions and agents link to
  them: when you rename or move a page, update those links in the same PR, and add the page to `docs/README.md`.
- `docs/docs/integrations/executors/assets/` holds executor scripts that the user documentation links to: keep their
  path.
- English only.

## Writing style

- Use active voice and present tense. Be clear and concise.
- Explain an acronym the first time a page uses it, for example **GRC (Governance, Risk and Compliance)**. Common
  technical acronyms (API, HTTP, JSON, REST, SQL, UI, URL, UUID…) need no expansion.
- Capitalize OpenAEV entities when they mean the OpenAEV object: Scenario, Simulation, Inject, Asset, Team, Payload,
  Finding, Executor, Collector, Injector, Tenant. Use lowercase for the generic sense.
- Use sentence case for headings, `##` for sections and `###` for subsections.
- Use tables for parameters and fields, numbered lists for steps, and code blocks with a language tag.
- Use GitHub alerts for emphasis: `> [!NOTE]`, `> [!TIP]`, `> [!WARNING]`, `> [!CAUTION]`. Put a title in bold on the
  first line of the alert when it helps.
- Link to other pages of this folder with relative paths, and to the user documentation with full
  `https://filigran.io/docs/` URLs.
- End pages with a `## What's next?` list of links, each followed by ` -- ` and a short description.

## Preview features

Document a preview feature like any other, and say it is one, naming its `PreviewFeature` constant: in a
`> [!NOTE]`, or inline where a note does not fit (a table, a diagram). Remove the mention when the backend removes the
constant.

The `<!-- filigran-*:start/end -->` blocks below are maintained by a sync tool: do not edit or remove them.

<!-- filigran-conventions:start -->
## Commit, PR & issue conventions

All commits, pull requests and issues in this repository follow the
[Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/)
specification with a GitHub issue reference:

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
  `(#1234)`, and every pull request must be linked to an issue.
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
