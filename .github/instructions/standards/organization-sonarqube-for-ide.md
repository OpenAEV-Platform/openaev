# SonarQube for IDE

> Source: [Notion — SonarQube for IDE](https://app.notion.com/p/2b58fce17f2a80b59dfbe99d28fc9fe1) · Area: Organization · Status: Mandatory

## What is SonarQube for IDE?

**SonarQube for IDE** (formerly SonarLint), by [Sonar](https://www.sonarsource.com/), is a free IDE extension. It finds and fixes coding issues in real time, with detailed guidance in context to help you understand, assess and fix each problem. This raises code quality and builds your skills.

## Why use it

- **Catch issues early**: find bugs and vulnerabilities during development, not in production.
- **Learn while you code**: get explanations of issues and best practices in real time.
- **Consistent code quality**: apply the same coding standards across the whole team automatically.
- **Faster PR reviews**: clean up common issues before submitting, so reviewers can focus on logic.
- **Reduce technical debt**: stop new technical debt where it starts.
- **Free and easy to use**: no cost, minimal setup, and it runs directly in your IDE.

## Installation

1. Open your IDE's plugin/extension marketplace.
2. Search for **SonarQube for IDE**.
3. Click **Install**, and restart your IDE if prompted.

## How to use it

### Automatic analysis

You can configure SonarQube for IDE to analyze files automatically as you edit them. Issues are underlined directly in your code.

### Manual analysis

You can also start an analysis manually:

1. **Analyze a single file:** right-click the file → **SonarQube for IDE** → **Analyze**.
2. **Analyze the whole project:** right-click the project root → **SonarQube for IDE** → **Analyze**.

### Understanding issues

When an issue is highlighted:

- **Hover** over it to see a short description.
- **Click** it to open the detailed explanation panel.
- Read the **Why is this an issue?** and **How can I fix it?** sections.
- Check the **severity level** (Blocker, Critical, Major, Minor, Info).

## Best practices and tips

### Before submitting a PR

Always run a SonarQube analysis before you submit a pull request, so code smells, bugs and security vulnerabilities are caught early.

### Address issues by priority

Fix issues in this order:

1. **Blocker and Critical**: security vulnerabilities and bugs that will cause failures.
2. **Major**: significant code smells and maintainability issues.
3. **Minor and Info**: style and minor improvements.

## Team work

### Configure your rules

You can choose which rules are active:

- Go to **Settings/Preferences** → **SonarQube for IDE**.
- Enable or disable specific rules to match the team's standards.
- If you think an issue is a false positive:
  - discuss it with the team before you disable the rule;
  - use `@SuppressWarnings` annotations sparingly, each with a comment explaining why.

### Regular reviews

Schedule regular reviews of your SonarQube reports to follow technical debt trends and prioritize cleanup work.

## Quick wins

1. Install the plugin (5 minutes).
2. Run an analysis on your current working branch.
3. Fix critical and blocker issues first (time varies).
4. Make it a habit to run an analysis before every PR.

## Resources

- Getting started guide: [Getting started | IntelliJ | Sonar Documentation](https://docs.sonarsource.com/sonarqube-for-intellij/getting-started)
- Rules reference: [rules.sonarsource.com](http://rules.sonarsource.com/)
- Official website: [Sonar](https://www.sonarsource.com/)

## Open items

- Dashboard stats.
- Add a default configuration to the repository and run the analysis from the CLI (`mvn sonar:sonar`). References:
  - <https://stackoverflow.com/questions/22068919/how-to-configure-maven-to-run-a-sonarqube-project-analysis-with-two-different-qu>
  - <https://stackoverflow.com/questions/14979530/why-does-the-maven-command-mvn-sonarsonar-work-without-any-plugin-configurati>
  - <https://docs.sonarsource.com/sonarqube-server/analyzing-source-code/scanners/sonarscanner-for-maven>
- Tooling integrated into the platform: the VP Technology is reviewing which tools can be used for this analysis.

## Reports

Track how SonarQube issues evolve on the main branch every 2 months:

| Date | Total | Blocker | High | Medium | Low | Info | TODO |
|---|---|---|---|---|---|---|---|
| 2025-11-24 | 3188 | 39 | 571 | 754 | 1328 | 496 | 116 |
| 2026-01-30 | 2297 | 24 | 431 | 612 | 704 | 526 | 100 |
