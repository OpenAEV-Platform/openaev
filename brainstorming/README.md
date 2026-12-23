# Brainstorming

Working design documents: the reasoning *behind* a decision, while it is still being made.

## What belongs here

Exploratory and in-flight design material for a feature that is not yet built — option comparisons,
schema spikes, risk lists, open questions, delivery plans. These documents are **living**: they get
reversed, re-scoped and rewritten as the work teaches us things.

## What does not

| Kind | Home | Why |
| --- | --- | --- |
| The **decision** — options weighed, choice made, consequences accepted | [`adr/`](../adr/) | Short, reviewed, numbered, dated. Stable enough to cite in two years |
| **How to work with a shipped mechanism** | [`docs/`](../docs/) | Plain Markdown, read on GitHub. Documents what exists, not what we intend |
| Reusable **agent prompts** | [`.github/prompts/`](../.github/prompts/) | Invoked as slash commands — a different kind of artifact entirely |

The distinction that matters: an ADR is *reviewed and stable*, a brainstorming doc is *honest and
current*. When the two disagree, the ADR is the one that was reviewed.

A feature typically produces one ADR and one folder here. Once it ships, the folder can be pruned and its
durable content promoted to `docs/`.

## Current

| Folder | Feature | Decision |
| --- | --- | --- |
| [`marking/`](./marking/) | Marking-based access control (STIX TLP/PAP) for assets | [ADR-009](../adr/ADR-009-marking-based-access-control.md) — Proposed |
| [`payload-approval/`](./payload-approval/) | Approval of payload versions before they run | [ADR-028](../adr/ADR-028-payload-drafts-are-payload-rows-with-an-approval-status.md) — Proposed (builds on ADR-019, ADR-020, ADR-021) |
| [`issue-8470-soc-approval/`](./issue-8470-soc-approval/) | SOC approval for scenarios from OpenCTI Security Coverages | None yet, no ADR |
