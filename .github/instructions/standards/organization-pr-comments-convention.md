# PRs - Comments convention

> Source: [Notion — PRs - Comments convention](https://app.notion.com/p/1c48fce17f2a800ca936e3e412dda9ea) · Area: Organization · Status: Mandatory

Use this convention to give context to your PR review comments.

## Format

```text
<label> [decorations]: <subject>
[discussion]
```

- `<label>`: the kind of comment.
- `[decorations]`: optional extra labels, in parentheses and separated by commas.
- `<subject>`: the main message of the comment.
- `[discussion]`: optional supporting statements, context, reasoning (the why), etc.

## Labels

| Label | Use |
|---|---|
| **praise:** | Highlights something positive. |
| **nitpick:** | A trivial, preference-based request. |
| **suggestion:** | Proposes an improvement to the current subject. |
| **issue:** | Points out a specific problem with the subject under review. |
| **todo:** | A small, trivial but necessary change. |
| **question:** | A possible concern that you are not sure is relevant. |
| **thought:** | An idea that came up during the review. |
| **chore:** | A simple task that must be done before the subject can be officially accepted. |
| **note:** | Always non-blocking; points out something the reader should be aware of. |
| **typo:** | A misspelling. |

## Decorations

| Decoration | Meaning |
|---|---|
| **(non-blocking)** | The comment **should not** stop the subject under review from being accepted. |
| **(blocking)** | The comment **should** stop the subject under review from being accepted until it is resolved. |
| **(if-minor)** | The author should resolve the comment only if the change turns out to be minor or trivial. |

## Examples

> **praise:** nice improvement 🤩❤️
> for example, the payloads page, I see less calls

> **todo (blocking):** remove comments before merging ;)

> **suggestion (non-blocking):** when possible, it's preferable to use a functional approach, since immutability and no side-effects reduce bugs and it can be more easy to understand the code

> **nitpick (non-blocking):** it's possible to access the index with `forEach`

## Source

<https://conventionalcomments.org/>
