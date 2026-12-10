# Splitting a Feature in several PRs

> Source: [Notion — Splitting a Feature in several PRs](https://app.notion.com/p/36c8fce17f2a8014901dc4a5a29401db) · Area: Organization · Status: Mandatory

This standard assumes you understand the branching model and policies described in the *Trunk-based delivery* page.

## Delivering a large feature into main

Do not deliver a large feature all at once. A single delivery:

- delays user value with long lead times;
- creates a big-bang effect;
- makes merging riskier;
- adds the overhead of maintaining a separate feature branch;
- puts releases at risk because it adds a large surface for functional testing.

Split each feature into the smallest coherent set of code contributions. Each contribution should be quick to merge and test, and fit into a release without disrupting the global flow.

## When to split

The Brainstorm phase is the best time to identify *chunks*. A chunk is a standalone deliverable, and together the chunks make up the overall feature. In the overall delivery cycle, Dev Brainstorm is the last step of the preparation phase. It comes before *Ready for dev* and before the branch is created.

## How to split

Each chunk is self-contained, with only the minimal dependencies needed for its part of the overall work.

Each chunk has:

- a narrow functional scope;
- a comprehensive manual testing method that covers that scope;
- comprehensive automated tests.

## How to materialise this in source control

Each chunk maps to exactly one PR. If a chunk needs several PRs, it was really several chunks.

Chunks may depend on each other, functionally or technically. For example, a service layer (chunk 1) may depend on a data model (chunk 0).

Chunks can be queued for review faster than they are reviewed. In that case:

- A PR (chunk) that depends only on what is already on `main` targets `main`.
- A PR (chunk) that depends on an earlier chunk may target that chunk's PR instead of `main`.
- Do not mix commits between PRs. Rebase dependent PRs cleanly on their target branch. Never merge the base into the branch.
- When the base PR is merged into `main`, rebase the dependent PR onto `main` **interactively** and drop every commit from the former base branch.

### Example

Functional dependencies: `main ← branch_0 ← branch_1`.

Initial state: `main@HEAD` is commit `Cm_0`.

`branch_0` log:

| Commit | Ref |
|---|---|
| `Cb0_2` | `branch_0` |
| `Cb0_1` | |
| `Cm_0` | `main` |

`branch_1` log:

| Commit | Ref |
|---|---|
| `Cb1_2` | `branch_1` |
| `Cb1_1` | |
| `Cb0_2` | `branch_0` |
| `Cb0_1` | |
| `Cm_0` | `main` |

`branch_0` is then squash-merged into `main`, so `main@HEAD` is now commit `Cm_1`.

`branch_1` log:

| Commit | Ref |
|---|---|
| `Cb1_2` | `branch_1` |
| `Cb1_1` | |
| `Cb0_2` | *was squash-merged* |
| `Cb0_1` | *was squash-merged* |
| `Cm_0` | no longer `main@HEAD` |

Rebase interactively:

```shell
git rebase -i main
```

```text
drop Cb0_1
drop Cb0_2
pick Cb1_1
pick Cb1_2
```

Result: `main@HEAD` is commit `Cm_1`.

`branch_1` log:

| Commit | Ref |
|---|---|
| `Cb1_2` | `branch_1` |
| `Cb1_1` | |
| `Cm_1` | `main@HEAD` |
