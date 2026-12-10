# Unit and component testing

> Source: [Notion — Unit and component testing](https://app.notion.com/p/3378fce17f2a8013b5bcf9d394df1d68) · Area: Front-end · Status: Mandatory

## Avoid business logic in React components

OpenAEV React components are typically difficult to harness because they depend on various helpers and states. Any business logic trapped in them is therefore difficult to test.

## Separate business logic from components

| File | Should contain | Should not contain |
| --- | --- | --- |
| Component code (`Component.tsx`) | Hook wiring, layout code, component state | Algorithms, business logic, reusable code |
| Business code (`Business.ts`) | Algorithms, business logic, reusable code | Hook wiring, layout code, component state |

## Implement tests using Vitest

### Test location

All tests go in a file under `openaev-front/src/__tests__`, with a subpath that mirrors the location of the production code:

- Production: `src/components/module/source.ts`
- Test: `src/__tests__/components/module/source.test.ts`

### Business logic

Harness `Business.ts` with `vitest` and implement tests for any business logic.

### Components

Ideally, a component can be rendered without calling APIs through hooks and without depending on the store.

If that is the case, also create render tests for the component, using the same file naming conventions and the same framework (`vitest`).
