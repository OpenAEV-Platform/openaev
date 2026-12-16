---
applyTo: "**/*"
description: "Code style shared by back and front: comments"
---

# Code Style

## Comments

- **Few**: add one only where the code cannot explain itself. Say why, never what.
- **One short line**. No story.
- **No history**: no ticket number, no mention of a removed tool or library, no change log (it goes in the PR description).
- **Never repeat the code**: no comment that restates the name or the line below.

```java
// Wrong
// #10469: since the refactoring, we now skip findings that were created
// by the old engine because they have no location.
// Loop over the findings
for (Finding finding : findings) {

// Right
// Old-engine findings have no location
for (Finding finding : findings) {
```

### Comments we keep

- `// Arrange` / `// Act` / `// Assert` in tests ([testing.instructions.md](testing.instructions.md))
- `// fds:keep-mui <reason>` on a MUI import ([frontend.instructions.md](frontend.instructions.md))
- `// FDS-WORKAROUND: ...` ([frontend.instructions.md](frontend.instructions.md#workaround-comments))
- The reason of a `nativeQuery = true` ([orm.instructions.md](orm.instructions.md#justify-every-native-query))
- The reason of a `skipRBAC = true` ([security.instructions.md](security.instructions.md))
