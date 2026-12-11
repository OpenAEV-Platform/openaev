# Documentation Guidelines

> Source: [Notion — Documentation Guidelines](https://app.notion.com/p/2648fce17f2a80a2959ee9a8e8fe6017) · Area: Documentation · Status: Mandatory

Follow these guidelines to keep the documentation **consistent, professional and user-friendly**.

## Writing style

- Prefer the **active voice**: write “Run the command” ✅, not “The command should be run” ❌.
- Use the **present tense** where possible.
- Cybersecurity terms: capitalize proper nouns and frameworks (**OpenBAS**, **MITRE ATT&CK**, **REST API**, **Payload**, **Asset**).
- Spell out acronyms the first time you use them (e.g. **IOC (Indicator of Compromise)**).

## Usage-driven approach (no “click-click” docs)

⚠️ Avoid documentation that only lists actions (*“click here, then click there”*).

Structure every section like this:

1. **What is this?** Define the concept.
2. **Why would I use it?** Explain the value and context.
3. **How do I do it?** Give clear steps, in order.
4. **Example**: add a realistic case (command, screenshot, workflow).
5. **What's next?** Point to related pages or next steps.

Always start with **usage and benefits**, then show **how to do it**.

### Descriptive example (avoid)

> Tags let you categorize elements.
>
> 1. Click on **Tags** in the menu.
> 2. Click on **Create Tag**.
> 3. Enter a name.
> 4. Click **Save**.

### Usage-driven example (preferred)

#### Tags

##### What is this?

**Tags** are labels you attach to scenarios, injects or results, so you can organize and find information more easily.

##### Why use it?

- Make searching easier (*find all “Phishing” scenarios in one click*).
- Improve tracking (*group the tests for a specific campaign*).
- Produce cleaner reports (*filter results by tag*).

##### How do I do it?

1. Go to the **Tags** section in the menu.
2. Click **Create Tag**.
3. Enter a clear, descriptive name (e.g. `Phishing`, `Ransomware`, `Training-2025`).
4. Save.
5. Apply the tag when you create or edit a scenario or inject.

##### Example

You are preparing a phishing awareness campaign.

- Create a tag called `Phishing-Training-2025`.
- Apply this tag to all related scenarios.
- In the **Reports** view, filter by `Phishing-Training-2025`. Only the results for this campaign are shown.

##### What's next?

- Assign tags to **agents** to separate environments (e.g. `Production`, `Lab`).
- Explore the **Reports** section to learn how to filter and analyze by tag.

## Tone and voice

- Be **clear, concise and educational**.
- Avoid unnecessary jargon. If you need technical terms, give context.
- Use **callouts** for emphasis:
  - ⚠️ Warnings
  - 💡 Tips
  - 🆕 New in version X.Y

## URIs, filenames and navigation (MkDocs standard)

- **Use `-` (hyphen).**
- **Never use `_` (underscore)** in:
  - page filenames;
  - MkDocs `nav` paths;
  - public documentation URLs.

Correct:

```text
usage/scenarios-and-simulations.md
```

Incorrect:

```text
usage/scenarios_and_simulations.md
```

## Structure

- Start each page with a **short introduction** that says what the page is about.
- Use **headings consistently**:
  - `##` for sections;
  - `###` for subsections.
- Add **links to related pages** for context.

## Images and diagrams

- Use screenshots, diagrams and workflow charts to make things clearer.
- For screenshots, always provide:
  1. a **global view** (navigation context);
  2. a **detail view** (the exact button or action).
- Prefer **diagrams** for architecture, workflows and complex relationships.
- Optimize images for the web (compressed, under 1 MB).
- Store all images under `/docs/[SECTION]/assets/`.
- Use descriptive filenames, e.g. `scenario-import-global.png`.

## Instructions and flow

- Use **numbered lists** for steps.
- Use **tables** for parameters, configuration options and field descriptions.
- Always put commands and configurations in **code blocks** with syntax highlighting.

## Examples

- Give **realistic examples** whenever possible.
- Show both the **input and the expected output** of commands.

## Pre-publish checklist

- [ ] Short introduction at the top of the page
- [ ] Consistent headings and tone
- [ ] At least one example per concept
- [ ] Screenshots/diagrams are clear, captioned and compressed
- [ ] Code blocks have syntax highlighting
- [ ] Related links added

## How to add documentation

See the README of the documentation repository.
