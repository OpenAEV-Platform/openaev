# Snyk for IDE

> Source: [Notion — Snyk for IDE](https://app.notion.com/p/2f48fce17f2a80ebb959cd41dfa88cc1) · Area: Organization · Status: Mandatory

## What is Snyk for IDE?

Snyk is a developer security platform. It finds and fixes vulnerabilities in code, open source dependencies, containers and infrastructure as code. It plugs directly into development workflows and CI/CD pipelines, so developers can find security issues early and fix them automatically.

## Why use it

- It catches vulnerabilities before they reach production, which reduces security risks and potential breaches.
- It fits into existing development tools and workflows, so security does not slow development down.
- It gives actionable fix suggestions and automated remediation, so issues are resolved quickly.

## Installation

1. Open your IDE's plugin/extension marketplace.
2. Search for **Snyk**.
3. Click **Install**, and restart your IDE if prompted.
4. In your Snyk account, enable the **Snyk Code** analysis and save.
5. You can now run the **Code Security** analysis.

## How to use it

### Automatic analysis

You can configure Snyk for IDE to analyze files automatically as you edit them. Issues are underlined directly in your code.

### Manual analysis

You can also start an analysis manually. To analyze the whole project, click the run button in the Snyk menu.

### Understanding issues

When an issue is highlighted:

- **Hover** over it to see a short description.
- **Click** it to open the detailed explanation panel.
- Read the **Overview** and/or **Details** section.
- Check the **Workaround** and/or **Remediation** section to see how to fix the vulnerability.

## Best practices and tips

### Before submitting a PR

Always run a Snyk analysis before you submit a pull request, so security vulnerabilities are caught early.

### Address issues by priority

Fix issues in this order:

1. Critical
2. High
3. Medium

## Team work

### GitHub issues

Currently open security issues: <https://github.com/OpenAEV-Platform/openaev/issues?q=is%3Aissue%20state%3Aopen%20label%3Asecurity>

### Regular reviews

Schedule regular reviews of your Snyk reports to follow technical debt trends and prioritize cleanup work.

## Quick wins

1. Install the plugin (5 minutes).
2. Run an analysis on your current working branch.
3. Make it a habit to run an analysis before every PR.

## Resources

- [Getting Started Guide](https://docs.snyk.io/discover-snyk/getting-started)
- [Official website](https://snyk.io/fr/)

## Reports

Track how Snyk issues evolve every 2 months.
