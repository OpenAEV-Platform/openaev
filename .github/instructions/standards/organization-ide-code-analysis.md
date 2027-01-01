# IDE code analysis: SonarQube and Snyk

> Source: [Notion — SonarQube for IDE](https://app.notion.com/p/2b58fce17f2a80b59dfbe99d28fc9fe1) · [Notion — Snyk for IDE](https://app.notion.com/p/2f48fce17f2a80ebb959cd41dfa88cc1) · Area: Organization · Status: Mandatory

Two IDE plugins analyze the code while you write it:

| Tool | Finds |
| --- | --- |
| **SonarQube for IDE** (formerly SonarLint, by [Sonar](https://www.sonarsource.com/)), free | Bugs, code smells and vulnerabilities, each with guidance to understand and fix it |
| **Snyk** | Vulnerabilities in code, open source dependencies, containers and infrastructure as code, with fix suggestions and automated remediation |

They catch issues during development rather than in production, teach best practices while you code, apply the
same standards across the team, let reviewers focus on logic, and stop new technical debt where it starts.

## Installation

1. Open your IDE's plugin/extension marketplace.
2. Search for **SonarQube for IDE**, then for **Snyk**.
3. Click **Install**, and restart your IDE if prompted.
4. Snyk only: in your Snyk account, enable the **Snyk Code** analysis and save. You can then run the **Code Security** analysis.

## How to use them

### Automatic analysis

Both plugins can analyze files automatically as you edit them. Issues are underlined directly in your code.

### Manual analysis

- **SonarQube:** right-click a file (or the project root, for the whole project) → **SonarQube for IDE** → **Analyze**.
- **Snyk:** click the run button in the Snyk menu to analyze the whole project.

### Understanding issues

When an issue is highlighted:

- **Hover** over it to see a short description.
- **Click** it to open the detailed explanation panel.
- SonarQube: read **Why is this an issue?** and **How can I fix it?**, and check the severity level.
- Snyk: read **Overview** and/or **Details**, then **Workaround** and/or **Remediation**.

## Rules

- Run both analyses before you submit every pull request.
- Fix issues in this order:

  | Order | SonarQube | Snyk |
  | --- | --- | --- |
  | 1 | Blocker and Critical: vulnerabilities and bugs that will cause failures | Critical |
  | 2 | Major: significant code smells and maintainability issues | High |
  | 3 | Minor and Info: style and minor improvements | Medium |

- SonarQube rules are set in **Settings/Preferences** → **SonarQube for IDE**. If you think an issue is a false positive:
  - discuss it with the team before you disable the rule;
  - use `@SuppressWarnings` annotations sparingly, each with a comment explaining why.

## Team work

- Currently open security issues: <https://github.com/OpenAEV-Platform/openaev/issues?q=is%3Aissue%20state%3Aopen%20label%3Asecurity>
- Schedule regular reviews of the SonarQube and Snyk reports to follow technical debt trends and prioritize cleanup work.

## Quick wins

1. Install the plugins (5 minutes each).
2. Run an analysis on your current working branch.
3. Fix blocker and critical issues first.
4. Make it a habit to run an analysis before every PR.

## Resources

- SonarQube: [Getting started | IntelliJ | Sonar Documentation](https://docs.sonarsource.com/sonarqube-for-intellij/getting-started), [rules.sonarsource.com](http://rules.sonarsource.com/)
- Snyk: [Getting Started Guide](https://docs.snyk.io/discover-snyk/getting-started), [official website](https://snyk.io/fr/)

## Reports

Track how issues evolve every 2 months. SonarQube, on the main branch:

| Date | Total | Blocker | High | Medium | Low | Info | TODO |
|---|---|---|---|---|---|---|---|
| 2025-11-24 | 3188 | 39 | 571 | 754 | 1328 | 496 | 116 |
| 2026-01-30 | 2297 | 24 | 431 | 612 | 704 | 526 | 100 |

## Open items (SonarQube)

- Dashboard stats.
- Add a default configuration to the repository and run the analysis from the CLI (`mvn sonar:sonar`). References:
  - <https://stackoverflow.com/questions/22068919/how-to-configure-maven-to-run-a-sonarqube-project-analysis-with-two-different-qu>
  - <https://stackoverflow.com/questions/14979530/why-does-the-maven-command-mvn-sonarsonar-work-without-any-plugin-configurati>
  - <https://docs.sonarsource.com/sonarqube-server/analyzing-source-code/scanners/sonarscanner-for-maven>
- Tooling integrated into the platform: the VP Technology is reviewing which tools can be used for this analysis.
