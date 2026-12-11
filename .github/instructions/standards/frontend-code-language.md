# Code Language

> Source: [Notion — Code Language](https://app.notion.com/p/1c48fce17f2a80969e9adab557cadf7d) · Area: Front-end · Status: Mandatory

TypeScript is essential for maintainability and confidence across the codebase.

## Use the generated `api-types`

- They are generated from the back-end Swagger/OpenAPI specification.
- Keep them up to date after back-end changes.
- Use them to annotate:
  - API responses (`UserOutput`, `ScenarioDTO`, etc.);
  - back-end related models;
  - the Redux/store state (if applicable).

These types mirror the back-end schema: prefer them over hand-written types whenever possible.

## Migrate legacy files to TypeScript

Gradually convert all `.js` and `.jsx` files to `.ts` and `.tsx`, to improve type safety and IDE support:

- Start with simple, stateless components.
- Add type annotations for props and state.
- Migrate shared utilities and hooks.

For help, see the Notion guide "Turning a .js file into a .tsx file".
