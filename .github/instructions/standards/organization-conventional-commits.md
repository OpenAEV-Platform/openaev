# Conventional Commits

> Source: [Notion — Conventional Commits](https://app.notion.com/p/29b8fce17f2a80a7bfbfdd4d8d4dfeb6) · Area: Organization · Status: Mandatory

## Definition

**Conventional Commits** is a standard way to write Git commit messages. It makes the commit history clearer, allows changelogs to be generated automatically, and makes version management (semantic versioning) simpler.

Reference: <https://www.conventionalcommits.org/en/v1.0.0/#summary>

## Commit message structure

Every commit message uses this format. `?` marks an optional part:

```text
<type>(<scope>?): <description> (#<issue-number>?)
```

The same format applies to all repositories: OpenAEV, Agent, Implant, Collectors, Injectors, Client Python and Documentation.

## Common commit types

| Type | Description |
|---|---|
| `feat` | A new feature |
| `fix` | A bug fix |
| `docs` | Documentation changes only |
| `style` | Code style or formatting changes (no effect on logic) |
| `refactor` | Code changes that neither fix a bug nor add a feature |
| `test` | Adding or updating tests |
| `chore` | Miscellaneous tasks (build, CI, dependencies, etc.) |

## Examples

```text
feat(frontend): improve dashboard chart loading (#310)
fix(backend): handle null values in user response
refactor(auth): simplify token refresh logic (#410)
refactor(core): extract shared validation logic (#278)
docs(readme): update setup instructions (#88)
chore(contributing): add commit convention section (#502)
```

## Common issues

- The issue linked in the merge commit must exist in the public repository. For OpenAEV, it must be in the OpenAEV project, not in a private repository.
- Use the issue number, not the PR number.

## Team rollout (adoption)

### Useful tools

- **Commitlint**: checks that commit messages use the right format.
- **Husky**: runs Git hooks that enforce the commit standards.
- **Standard Version / semantic-release**: automates changelog generation and version bumps.

### Git hooks

The repository provides Git hooks in `.github/hooks` (added in [PR #4346](https://github.com/OpenAEV-Platform/openaev/pull/4346)):

- `commit-msg`: checks the commit message format.
- `pre-commit`: runs Spotless.

After you add the hook scripts, point your Git configuration to them:

```shell
git config core.hooksPath .github/hooks
```

### Running Maven from the IntelliJ terminal

`mvn` and `java` must be available in the terminal (for example, IntelliJ's terminal) for the hooks to run:

1. Add IntelliJ's bundled Maven to `PATH` and check it (PowerShell):

   ```powershell
   $env:PATH = "<IntelliJ install dir>\plugins\maven\lib\maven3\bin;$env:PATH"
   mvn -v
   ```

2. Set the `JAVA_HOME` system environment variable to a JDK 21 installation.
3. Generate the Maven wrapper:

   ```shell
   mvn -N io.takari:maven:wrapper
   ```

## Related

- *Commit message/PR title standard* (Notion page)
