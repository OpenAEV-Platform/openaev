# Formatting

> Source: [Notion — Formatting](https://app.notion.com/p/1c48fce17f2a801ebbdade0b4105490d) · Area: Back-end · Status: Mandatory

Reference: [Google Java Style Guide](https://google.github.io/styleguide/javaguide.html), enforced by Spotless (see below).

## Spotless

Formatting uses [Spotless](https://github.com/diffplug/spotless), configured with [google-java-format](https://github.com/google/google-java-format) in the `GOOGLE` style (root `pom.xml`).

### Command line

Prerequisite: Maven (`mvn`) installed locally.

To check all files, run this at the project root:

```bash
mvn spotless:check
```

To format all files, run this at the project root:

```bash
mvn spotless:apply
```

### IntelliJ Spotless Applier plugin

The [Spotless Applier](https://plugins.jetbrains.com/plugin/22455-spotless-applier) plugin was tested and works well.

To run it on save, go to `Settings` > `Tools` > `Actions on Save` and enable `Run spotless`.

### IntelliJ Maven project

After you reload the Maven project, Spotless appears in the Maven plugins list. Double-click a goal to check or apply the formatting.

### Git hook

The repository's `pre-commit` hook runs Spotless: see [Conventional Commits → Git hooks](organization-conventional-commits.md#git-hooks).
