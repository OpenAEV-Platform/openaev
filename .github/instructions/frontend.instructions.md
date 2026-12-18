---
applyTo: "openaev-front/**/*.ts,openaev-front/**/*.tsx,openaev-front/**/*.js,openaev-front/**/*.jsx"
description: "Frontend React/TypeScript conventions: components, Filigran Design System, MUI, forms, permissions, i18n, Redux"
---

# Frontend Conventions

## Scope of a Pull Request

- **Search before writing**: reuse the existing component, hook, helper or constant before adding one; when two
  places need the same code, extract one shared version. The same logic written twice that would change for the same reason is blocking in review.

## File Structure

- Use `snake_case` for folder names, one folder per feature, one file per behavior
- Split by behavior: `{feature}-action.ts`, `{feature}-helper.d.ts`, `{feature}-schema.ts`
- Pages in `src/admin/components/{section}/{feature}/`

## TypeScript

- Use auto-generated `api-types.d.ts` — prefer over manual types; what the generator does not cover goes in `api-types-custom.d.ts`
- **No new `.js` / `.jsx` file under `src`**: write `.ts` / `.tsx` (enforced by `no-restricted-syntax` in `eslint.config.js`). The JavaScript files that still exist are listed in `legacyJsFiles` in `eslint.config.js`. Never add a file to that list: a file renamed to `.ts` / `.tsx` leaves it
- Migrate `.js`/`.jsx` → `.ts`/`.tsx` when touching files: rename with `git mv` first (a pure rename), then add the types in a separate commit, with no change of logic
- TypeScript strict mode, annotate API responses with generated types
- No `any` types, no `@ts-ignore` without explanatory comment
- Props defined via explicit `interface Props` (not inline); no prop that no call site passes; over 8 props → split the component or use a context
- Prefer a default export for a module's main component; helpers, constants and hooks modules may use named exports
- Never export a mutable binding (`export let` / `export var`): export a `const`, or a getter/setter function (enforced by `custom-rules/no-mutable-exports`)
- No Ramda: write native JavaScript (array methods, spread, optional chaining). Ramda has been removed: never add the dependency or a `ramda` import back (blocked by `no-restricted-imports`)

## Design System & Layout

UI components come from the **Filigran Design System** (`@filigran/design-system`). MUI is legacy: it stays only where the library has no equivalent yet.
Docs: <https://silver-doodle-mnyv84e.pages.github.io> (machine-readable: `/llms-full.txt`).

- **Library first** — wherever the library ships a component, use it (Button, IconButton, Tooltip, Chip, Badge, Paper, Text, Tabs, Menu, Select, Combobox, Input, Textarea, SearchField, Checkbox, Radio, Switch, DatePicker, TimePicker, Spinner, ProgressBar, Breadcrumbs, Header/Navbar…). The enforced list is `fds-migration/mui-regression-policy.generated.json` (`enforced`) — `Typography` → `Text`, `Autocomplete` → `Combobox`, `CircularProgress` → `Spinner`, `LinearProgress` → `ProgressBar`, `MenuItem` → `Menu`. Existing MUI usages of these are legacy: don't add new ones
- **Still MUI** (no library equivalent yet): `Dialog`, `Drawer`, `Popover`, `Accordion`, `Alert`, `Card`, `Avatar`, `Divider`, `TablePagination`, text-labelled `ToggleButtonGroup`, split buttons, filter chips. Icon glyphs (`@mui/icons-material`) stay MUI everywhere
- **Missing component → flag, never fork** — no local look-alike of a library component. Keep the MUI site with a `// fds:keep-mui <reason>` comment on (or right above) the import line; the reason is mandatory
- **Use the whole library component** — a library container with MUI controls inside is not an adoption (MUI keeps its own focus/hover/selected states)
- **No MUI for layout** — use native HTML (`div`, `section`, `header`)
- Styling: `sx` on MUI components, `style` on library components (they accept no `sx`) — never `makeStyles` / `withStyles` in new code
- **`sx` → `style` changes units**: a bare number in `sx` is `theme.spacing()` units (`p: 2` = 16px, `gap: 1.5` = 12px), in `style` it is pixels. Convert every spacing value (padding, margin, gap, top/left…) explicitly when moving it
- **No arbitrary Tailwind utilities** — the app has no Tailwind build; `@filigran/design-system/dist/index.css` only ships the utilities the library itself uses. A class absent from that sheet fails silently (no build, lint or console error) — check it is in the installed `dist/index.css` before relying on it. Library token classes are fine; product geometry goes in `style` / `theme.spacing()`
- **Library CSS is layered and loses to unlayered product CSS** (`body a` from CssBaseline, global classes like `.paper`, `:focus { outline: 0 }`) whatever the specificity — when a converted element also carries a global class, the class wins over the library prop
- **Never edit `src/components/fds-tokens.generated.ts`** (or its `.meta.json`) — regenerate it from the library (`pnpm generate:mui-bridge`). Never invent a token value: a colour with no token is a gap to report, not to improvise

### Colours & tokens

- Colours come from the theme (`theme.palette.*`, wired to the token bridge) or from library tokens (`var(--…)`) — no hardcoded `#hex` / `rgba()`
- Radius, spacing and typography come from the theme or library tokens too: `borderRadius` is `var(--radius-*)` or `theme.shape.borderRadius` (never `'2px'`; `'50%'` for a circle is fine), gaps and padding use `theme.spacing()` or tokens, font sizes use `theme.typography` (a fixed `width` / `height` is fine)
- **Never `alpha()` / `darken()` / `lighten()` on a value that may be a token** — MUI parses it in JS and throws on `var(--…)`, crashing the component. Use `tint(colour, percent)` from `utils/tint.ts` (CSS `color-mix`). `alpha()` stays fine on a value that is a hex by construction (theme palette entry, user branding colour). Guarded by `__tests__/utils/tokenColoursNotInAlpha.test.ts`
- Token names: write to the per-layer **base** (`--token-layer-N`), read the **alias** (`--token`, scoped by `.layer-N`), never a diluted `-transparency-NN` variant. An unresolvable `var()` invalidates the whole declaration silently
- Floating surfaces hosting forms (drawers, dialogs) use `fdsLayerClass(SURFACE_LAYER)` + `layerInputVars` from `utils/fdsLayer.ts` so library inputs stay visible on their background

### Library components — rules that are easy to get wrong

- **Read the component signature before swapping** — `icon`, `startIcon`, `label` and `children` are not interchangeable (e.g. `IconButton` takes `icon={<Add />}`; a child is overwritten and the button renders empty, silently in `.jsx`). Name the variant/priority explicitly: defaults are not neutral (`iconButtonVariants({})` is a filled primary button)
- **Button**: `contained` → `priority="primary"` (default), `outlined` → `"secondary"`, `text` → `"tertiary"`; `color="error|warning"` → `variant="destructive"`; EE / gradient → `variant="highlight"`; AI actions → `variant="ia"`. Dialog/drawer footers: affirmative (Create/Update/Confirm) → primary, Cancel → `priority="secondary"`, irreversible confirm (Delete) → `variant="destructive"`. A button that submits says `type="submit"`
- **Sizes**: default (36px) in page/list/detail headers, dialog and drawer footers/headers, bulk toolbars; `size="sm"` (24px) in list rows, forms, cards and `Paper` header rows (any control in a 24px header row must be `sm` — `ButtonCreate` has `size="sm"` for that). MUI icons inside a library `Button` get `fontSize="small"`
- **Navigation is a real link** — a button, chip or card that navigates wraps the router `Link` / `<a>` (`asChild`, icon inside the anchor since `startIcon` is ignored under `asChild`; chips use `chipLink.ts`), never an `onClick={navigate}` (keeps ⌘-click, new tab, copy link)
- **Accessible names**: `IconButton` always gets an `aria-label` (a `Tooltip` does not name it). `Badge` wraps the control (not the icon) and dots carry `accessibleText`
- **Tooltip**: compound `Tooltip` / `TooltipTrigger` / `TooltipContent`; the `TooltipProvider` is mounted once in `index.tsx`
- **Chip**: tone via `severity` (status ladders: `statusSeverity` / `colorStyleSeverity` in `utils/statusUtils.ts`); `color` accepts a hex only (data-driven colours); `onDelete` needs a `deleteLabel`; a chip in a list cell gets `maxWidth: '100%'` so the library truncates it
- **Tabs**: routed bars are `TabsTrigger asChild` around the `Link` with `aria-current="page"` and `panels="external"`; values are strings; `TabsContent forceMount` stays visible, so the caller sets `hidden` on inactive panels
- **Paper**: `padding` takes only `0|8|16|24|32` (anything else renders 0px — untyped in `.jsx`); use the `title` / `action` slots; pass `title={undefined}`, never `''` (an empty string renders an empty header band). Only first-level page containers become `Paper` — never a surface inside a tooltip, drawer, popover, menu or dialog. Converting a hand-painted `Box` surface means changing the **tag** (`<Box sx>` → `<Paper style>`), not just removing its `sx`. A `Paper` with a title inside a flex container needs a `gridTemplateColumns: 'minmax(0, 1fr)'` parent to stretch and truncate
- **Typography copied from the library**: use the composite class whole (`content-compact text-default-secondary`, see `LibHeaderRow.tsx`), never its decomposed utilities (they lose the weight)
- **Mixed file**: when a file keeps a MUI component next to its library counterpart, alias the library import (`import { Paper as FdsPaper } from '@filigran/design-system'`) and rename the closing tag too. Prefer converting a file whole

### Workaround comments

- One line per site, prose elsewhere: `// FDS-WORKAROUND: <summary> — remove when <condition> — see <upstream issue>`
- Only for a real library gap with a removal condition; product behaviour that is nobody's debt gets a plain factual comment

## Comments

- General rule for all code: [code-style.instructions.md](code-style.instructions.md#comments)
- `@ts-ignore` and `// fds:keep-mui` always carry their reason

## Forms

- Zod for validation, React Hook Form for management
- Atomic form fields: `TextFieldController`, `SelectFieldController`, etc. (they render the library fields — `TextFieldFds` binds `Input` / `Textarea`)
- Field `name` = JSON property name from API
- Form values typed with the API `*Input` of `api-types.d.ts`; the schema is `zodImplement<Input>().with({...})`, so the compiler rejects a missing, extra or wrongly typed field, handed to `zodResolver`
- A schema with translated messages is built in `useMemo` on `t`, so its messages follow the user's language without being rebuilt on every render
- Fields are the `*FieldController` of `src/components/fields`, which read the form from `FormProvider`
- A form hosting a `required` library field sets `noValidate` — the library sets the native `required` attribute, and without it the browser blocks submit before the Zod message shows
- A form in a `Drawer` submits through `handleSubmitWithoutPropagation`
- Library field labels only (`SelectLabel`, `ComboboxLabel`) — never a MUI `InputLabel` next to a library field. `Select` renders no wrapper: put label + trigger in a column container when the parent is a row/grid
- Migrating a final-form form: list how main shows each server refusal — a toast, a message under a field (final-form reads the error bag `onSubmit` returns and `OldTextField` renders `meta.submitError`), a status `ErrorHandler` silences (401, 404), a field the API names differently from the form — and write one test per case. React Hook Form ignores what `onSubmit` returns, so a case left out shows the user nothing, and the diff does not show it

## Permissions (CASL)

- Capability: `ability.can(ACTIONS.MANAGE, SUBJECTS.ASSESSMENT)`
- Grant: `ability.can(ACTIONS.MANAGE, SUBJECTS.RESOURCE, resourceId)`
- Create/Edit: wrap with `<Can I={ACTIONS.MANAGE} a={SUBJECTS.X}>`
- Delete: `ability.can()` in popover entries
- New subject → add in `src/utils/permissions/types.ts`

## i18n

- Every user-facing string goes through `t()`
- Call `t()` as early as possible — pass translated strings, not raw keys
- Null-check backend strings before `t()` (crashes on null/undefined)
- Keys = English text: `t('Tenant name')`
- **A new or changed user-facing string gets its English key in `src/utils/lang/en.json`**: `yarn extract-translation`
  adds the plain `t('…')` calls, add the others by hand (placeholders, double quotes, `.ts` files, texts passed as props)
- **Never write the eight other language files yourself**: translation runs through DeepL, which an agent cannot reach.
  Once the English keys are in, tell the user to run `SUBSCRIPTION_KEY=<DeepL key> yarn auto-translation:all`, which
  translates the missing keys and sorts the files, then `yarn i18n-checker`. Steps and rules: `docs/translations.md`
- Reuse the product's existing terms in every language (the same word as OpenCTI): "marquage", not "balisage"

## Data Loading & State

- **Paginated lists** (new pattern): `useQueryableWithLocalStorage` + `PaginationComponentV2` + `SortHeadersComponentV2`; an API list that can exceed 50 items is paginated
- A `useEffect` that fetches data has a complete dependency array
- **Feature hook**: `use{Feature}s.ts` with `useState` + `useCallback` for local state (add/update/remove)
- **Actions**: simple API calls in `actions/{feature}/{feature}-actions.ts` using `simpleCall` / `simplePostCall`