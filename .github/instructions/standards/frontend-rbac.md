# RBAC

> Source: [Notion — RBAC](https://app.notion.com/p/25e8fce17f2a80e2b34edc92c0c465b5) · Area: Front-end · Status: Mandatory

## Where permissions live

Everything related to front-end permissions is in `src/utils/permissions/` of the front-end module (written as `openbas-front/src/utils/permissions/` in the source page, before the rename to OpenAEV):

- `ability.ts`: the CASL logic. Rules are built here from capabilities and grants.
- `PermissionsProvider.tsx`: the provider.
- `parserRbac.ts`: parses the capabilities and grants received into an action, a subject and an ID (for grants).
- `ProtectedRoute.tsx`: when a user follows a link to a page they have no rights to, shows an error message saying they lack the rights.
- `scenarioPermissions.ts` / `simulationPermissions.ts`
- `NoAccess.tsx` / `RestrictionAccess.tsx`: error messages.
- `types.ts`: the allowed actions and subjects.

## Rules for using CASL tags

CASL reference: [https://casl.js.org/v6/en/package/casl-react](https://casl.js.org/v6/en/package/casl-react)

### Create / update actions

Wrap the component (e.g. `<CreateExample />`) in a `<Can I />` tag with the matching action and subject:

```tsx
<Can I={ACTIONS.MANAGE} a={SUBJECTS.EXAMPLE}>
  <CreateExample />
</Can>
```

### Delete actions

In a component-specific popover (e.g. `RolePopover.tsx`):

```tsx
<ButtonPopover entries={entries} variant="icon" />
```

Each entry has a `userRight` set with `ability.can`:

```ts
entries = [{
  label: t('Delete'),
  action: () => handleDelete(),
  userRight: ability.can(ACTIONS.DELETE, SUBJECTS.EXAMPLE),
}];
```

For popovers that do not use `<ButtonPopover />`:

- Condition each `<MenuItem />` on its matching capability.
- If the `<IconButton />` must be hidden when the user has none of the capabilities, condition it too.

### Scenarios and simulations: grants

There are two contexts:

- `useScenarioPermissions`
- `useSimulationPermissions`

They are called in `scenario/index.ts` and `simulation/index.ts` respectively:

```tsx
const permissionsContext: PermissionsContextType =
  { permissions: useScenarioPermissions(scenario.scenario_id) };

const permissionsContext: PermissionsContextType =
  { permissions: useSimulationPermissions(exercise.exercise_id, exercise) };
```

In these contexts, constants such as `canAccess` and `canManage` are built from the action and the ID:

```ts
const canAccess = ability.can(ACTIONS.ACCESS, SUBJECTS.RESOURCE, exerciseId)
  || ability.can(ACTIONS.ACCESS, SUBJECTS.ASSESSMENT);
```

They are then accessed like this:

```tsx
const { permissions } = useContext(PermissionsContext);

{permissions.canManage && <CreateBlabla />}
```

Grant rights can also be checked directly:

```tsx
ability.can(ACTIONS.ACCESS, SUBJECTS.RESOURCE, exerciseId)

<Can I={ACTIONS.ACCESS} a={SUBJECTS.RESOURCE} field={exerciseId}>
  ...
</Can>
```
