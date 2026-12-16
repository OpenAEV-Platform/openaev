---
name: review-docs
description: >-
  Finds technical pages of docs/ left out of date by a change. Use when reviewing or
  modifying code that a page of docs/ describes (APIs, configuration, architecture, deployment).
---

# Review Docs

`docs/` holds only the technical documentation, listed in `docs/README.md`. The user documentation is generated at
https://filigran.io/docs/ from the code: never ask for a user page in this repository.

## Step 1: Identify all changed files in the PR

```bash
# Get all files changed in this PR compared to the base branch
gh pr diff --name-only
```

If `gh pr diff` is unavailable (e.g. not in a PR context), fall back to:

```bash
git fetch origin main
git diff --name-only $(git merge-base HEAD origin/main)
```

Separate the changed files into two categories:
- **Code files**: anything in `openaev-api/`, `openaev-model/`, `openaev-front/src/`, `openaev-front/scripts/`,
  `openaev-front/package.json`, `openaev-framework/`
- **Doc files**: anything in `docs/`

If there are zero code files changed: output `PASS` and stop.

## Step 2: Find the technical pages concerned

Match each code file against the **Code-to-Doc Mapping** table in `.github/agents/docs-reviewer.agent.md`.

```bash
gh pr diff --name-only | grep -iE "attack[-_]?path|/api/snapshot/|snapshotobservation|utils/lang/|i18n|front/scripts/|front/package\.json"
gh pr diff --name-only | grep -E "TxCtx|TenantStatementInspector|archunit_store|[Tt]enant"
gh pr diff --name-only | grep -E "[Ii]njector|[Cc]ollector|[Ee]xpectation|InjectApi|ratelimit|PreviewFeature"
# Endpoints with their own section in docs/rest-api.md
gh pr diff --name-only | grep -E "/api/graph/|AssetLink|AssetBulk|EndpointApi|AssetFreshness|[Rr]eachability|FindingRetest|TenantSettingsApi|ScenarioApi|FindingApi|MarkingDefinition(Exporter|Importer)|[Xx]tm[Hh]ub|rest/dashboard/"
```

Then, for each page that may be concerned, search the page for the names the PR changes (classes, methods, routes,
fields, scripts):

```bash
# Example: does a page cite a class, a route or a preview flag the PR touches?
grep -n "TenantStatementInspector" docs/*.md
grep -n "/api/injects/expectations" docs/*.md
grep -n "/findings/retest" docs/rest-api.md
grep -n "CREDENTIAL_ASSET" docs/*.md
```

If no page is concerned: output `PASS` and stop.

## Step 3: Decide whether each concerned page is now wrong

For each concerned page, read the section that covers the change and the diff side by side:

- **Now wrong**: the page describes a behavior, rule, route, field or step that the PR changes or removes
- **Incomplete**: the PR adds a rule or a step to the mechanism, and a developer following the page would miss it
- **Stale name**: the page cites a class, method, file or script that the PR renames or moves
- **Still right**: the change is internal to the mechanism and the page stays true

Check whether the page itself is in the changed files:

```bash
gh pr diff --name-only | grep "^docs/"
```

## Step 4: Assign severity

- **Now wrong**, page not updated: 🟠 HIGH
- **Incomplete**, page not updated: 🟡 MEDIUM
- **Stale name**, page not updated: 🟢 LOW

## Step 5: Check for linked documentation issues

```bash
# Read the PR description for linked issues mentioning "doc" or "documentation"
gh pr view --json body,title,labels 2>/dev/null || echo "Not in a PR context"
```

If the PR description or a linked issue mentions a follow-up documentation task:
- Acknowledge it in the review
- Downgrade gap severity by one level (but never below 🟢)

## Step 6: Compile findings

Generate the Documentation Review Summary following the output format
defined in `.github/agents/docs-reviewer.agent.md`.

For each gap, give:
- The code file and what changed
- The page and the section to update, and what it should now say
- What a developer following the page would get wrong

If a technical page WAS updated alongside code, acknowledge it with 👏 praise.
