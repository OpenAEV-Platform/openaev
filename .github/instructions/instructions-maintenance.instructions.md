---
applyTo: "AGENTS.md,**/CLAUDE.md,.github/copilot-instructions.md,.github/instructions/**,.github/agents/**,.github/prompts/**,.claude/**"
description: "Editing instruction files, agents, skills and CLAUDE.md files"
---

# Instruction Files Maintenance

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
| `chaining-engine.instructions.md` | `chaining-engine-reviewer.agent.md` |

When a package is added under `openaev-api/src/main/java/io/openaev/`, add `openaev-api/src/main/java/io/openaev/<pkg>/**` to the `applyTo` of `multi-tenancy.instructions.md` and `multi-tenancy-reference.instructions.md`. The list leaves out `migration` on purpose: tenant rules for migrations live in `migration.instructions.md` › Tenant Columns.

If no agent exists yet for a new instruction file → create one following the pattern in `migration-reviewer.agent.md`.

Claude Code ignores `applyTo`: it loads each instruction file through a one-line `@` import in the `CLAUDE.md` of the
folders it covers (e.g. `openaev-front/CLAUDE.md`). When you add an instruction file or change an `applyTo`, add or move
those imports in the same PR. Single files outside a dedicated folder go in the `paths` of a pointer rule in
`.claude/rules/` (see `chaining-engine.md`). Never copy instruction content.
Never add a file to `io/openaev/migration/` (the Migrations Guard CI job rejects it): its imports live in `openaev-api/CLAUDE.md`.
A folder with its own `AGENTS.md` (e.g. `docs/`, `fds-migration/`) also needs a `CLAUDE.md` next to it containing
`@AGENTS.md`: once a root `CLAUDE.md` exists, Claude Code no longer reads `AGENTS.md` files on its own.
