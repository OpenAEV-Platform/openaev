---
applyTo: "openaev-front/**/*.ts,openaev-front/**/*.tsx,openaev-front/**/*.js,openaev-front/**/*.jsx"
description: "Frontend reference for coding agents: folder layout, Filigran Design System details, forms, permissions, translations, data loading"
excludeAgent: "code-review"
---

# Frontend Reference

Review rules live in `frontend.instructions.md`. This file holds the details needed while writing code.
Filigran Design System docs: <https://silver-doodle-mnyv84e.pages.github.io> (machine-readable: `/llms-full.txt`).

## File Structure

- Use `snake_case` for folder names, one folder per feature, one file per behavior
- Split by behavior: `{feature}-action.ts`, `{feature}-helper.d.ts`, `{feature}-schema.ts`
- Pages in `src/admin/components/{section}/{feature}/`

## TypeScript

- What the generator does not cover goes in `api-types-custom.d.ts`
- The JavaScript files that still exist are listed in `legacyJsFiles` in `eslint.config.js`. Never add a file to that list: a file renamed to `.ts` / `.tsx` leaves it
- Migrate `.js`/`.jsx` → `.ts`/`.tsx` when touching files: rename with `git mv` first (a pure rename), then add the types in a separate commit, with no change of logic
- Prefer a default export for a module's main component; helpers, constants and hooks modules may use named exports

## Design System details

- The enforced list is `fds-migration/mui-regression-policy.generated.json` (`enforced`)
- **No arbitrary Tailwind utilities** — the app has no Tailwind build; `@filigran/design-system/dist/index.css` only ships the utilities the library itself uses. A class absent from that sheet fails silently (no build, lint or console error) — check it is in the installed `dist/index.css` before relying on it. Library token classes are fine; product geometry goes in `style` / `theme.spacing()`
- **Library CSS is layered and loses to unlayered product CSS** (`body a` from CssBaseline, global classes like `.paper`, `:focus { outline: 0 }`) whatever the specificity — when a converted element also carries a global class, the class wins over the library prop
- **Never edit `src/components/fds-tokens.generated.ts`** (or its `.meta.json`) — regenerate it from the library (`pnpm generate:mui-bridge`)
- Token names: write to the per-layer **base** (`--token-layer-N`), read the **alias** (`--token`, scoped by `.layer-N`), never a diluted `-transparency-NN` variant. An unresolvable `var()` invalidates the whole declaration silently
- Floating surfaces hosting forms (drawers, dialogs) use `fdsLayerClass(SURFACE_LAYER)` + `layerInputVars` from `utils/fdsLayer.ts` so library inputs stay visible on their background
- `tint()` guard: `__tests__/utils/tokenColoursNotInAlpha.test.ts`

### Library components

- **Read the component signature before swapping** — `icon`, `startIcon`, `label` and `children` are not interchangeable (e.g. `IconButton` takes `icon={<Add />}`; a child is overwritten and the button renders empty, silently in `.jsx`). Defaults are not neutral (`iconButtonVariants({})` is a filled primary button)
- **Sizes**: `ButtonCreate` has `size="sm"` for 24px header rows. MUI icons inside a library `Button` get `fontSize="small"`
- **Navigation**: icon inside the anchor since `startIcon` is ignored under `asChild`; chips use `chipLink.ts`
- **Tooltip**: compound `Tooltip` / `TooltipTrigger` / `TooltipContent`; the `TooltipProvider` is mounted once in `index.tsx`
- **Chip**: status ladders: `statusSeverity` / `colorStyleSeverity` in `utils/statusUtils.ts`
- **Tabs**: routed bars are `TabsTrigger asChild` around the `Link` with `aria-current="page"` and `panels="external"`; values are strings; `TabsContent forceMount` stays visible, so the caller sets `hidden` on inactive panels
- **Paper**: use the `title` / `action` slots. A `Paper` with a title inside a flex container needs a `gridTemplateColumns: 'minmax(0, 1fr)'` parent to stretch and truncate
- **Typography copied from the library**: use the composite class whole (`content-compact text-default-secondary`, see `LibHeaderRow.tsx`), never its decomposed utilities (they lose the weight)
- **Mixed file**: when a file keeps a MUI component next to its library counterpart, alias the library import (`import { Paper as FdsPaper } from '@filigran/design-system'`) and rename the closing tag too. Prefer converting a file whole

## Forms

- Atomic form fields: `TextFieldController`, `SelectFieldController`, etc. — the `*FieldController` of `src/components/fields`, which read the form from `FormProvider` and render the library fields (`TextFieldFds` binds `Input` / `Textarea`)
- The schema is `zodImplement<Input>().with({...})`, handed to `zodResolver`, so the compiler rejects a missing, extra or wrongly typed field
- `Select` renders no wrapper: put label + trigger in a column container when the parent is a row/grid

## Permissions (CASL)

- Capability: `ability.can(ACTIONS.MANAGE, SUBJECTS.ASSESSMENT)`
- Grant: `ability.can(ACTIONS.MANAGE, SUBJECTS.RESOURCE, resourceId)`
- Delete: `ability.can()` in popover entries

## i18n

- `yarn extract-translation` adds the plain `t('…')` calls to `src/utils/lang/en.json`; add the others by hand (placeholders, double quotes, `.ts` files, texts passed as props)
- Translation runs through DeepL, which an agent cannot reach. Once the English keys are in, tell the user to run `SUBSCRIPTION_KEY=<DeepL key> yarn auto-translation:all`, which translates the missing keys and sorts the files, then `yarn i18n-checker`. Steps and rules: `docs/translations.md`

## Data Loading & State

- **Paginated lists** (new pattern): `useQueryableWithLocalStorage` + `PaginationComponentV2` + `SortHeadersComponentV2`
- **Feature hook**: `use{Feature}s.ts` with `useState` + `useCallback` for local state (add/update/remove)
- **Actions**: simple API calls in `actions/{feature}/{feature}-actions.ts` using `simpleCall` / `simplePostCall`
