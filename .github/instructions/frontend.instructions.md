---
applyTo: "openaev-front/**/*.ts,openaev-front/**/*.tsx,openaev-front/**/*.js,openaev-front/**/*.jsx"
description: "Frontend review rules: components, Filigran Design System, MUI, forms, permissions, i18n, Redux"
---

# Frontend Rules

## Reuse

- Reuse the existing component, hook, helper or constant. The same logic written twice that would change for the same reason is blocking.

## TypeScript

- Never add a `.js` / `.jsx` file under `src`; write `.ts` / `.tsx`. Never add a file to `legacyJsFiles` in `eslint.config.js`.
- Never use `any`. `@ts-ignore` must carry its reason.
- Type API data with the generated `api-types.d.ts`; never redeclare a type it already has.
- Props use an explicit `interface Props`, not inline. No prop that no call site passes. Over 8 props: split the component or use a context.
- Never `export let` / `export var`: export a `const` or a getter/setter function.
- Never import `ramda` or add it back: write native JavaScript.

```ts
// Wrong
interface Tag { tag_id: string; tag_name: string }
const names = R.map((t) => t.tag_name, tags);

// Right
import type { Tag } from '../../utils/api-types';
const names = tags.map(tag => tag.tag_name);
```

## Design System

UI components come from `@filigran/design-system`. MUI is legacy.

- Use the library component wherever it exists (Button, IconButton, Tooltip, Chip, Badge, Paper, Text, Tabs, Menu, Select, Combobox, Input, Textarea, SearchField, Checkbox, Radio, Switch, DatePicker, TimePicker, Spinner, ProgressBar, Breadcrumbs, Header/Navbar). `Typography` → `Text`, `Autocomplete` → `Combobox`, `CircularProgress` → `Spinner`, `LinearProgress` → `ProgressBar`, `MenuItem` → `Menu`. No new MUI usage of these.
- Still MUI (no library equivalent): `Dialog`, `Drawer`, `Popover`, `Accordion`, `Alert`, `Card`, `Avatar`, `Divider`, `TablePagination`, text-labelled `ToggleButtonGroup`, split buttons, filter chips. `@mui/icons-material` icons stay MUI.
- Missing library component: never write a local look-alike. Keep MUI with `// fds:keep-mui <reason>` on or above the import; the reason is mandatory.
- Never put MUI controls inside a library container: use the whole library component.
- No MUI for layout: use `div`, `section`, `header`.
- Never `makeStyles` / `withStyles`. Use `sx` on MUI, `style` on library components.
- Moving `sx` to `style`: convert every spacing number (`p: 2` = 16px in `sx`, 2px in `style`).
- Never use a Tailwind class that is not in the library `dist/index.css` (no Tailwind build; it fails silently).
- Never edit `src/components/fds-tokens.generated.ts` or its `.meta.json`.

```tsx
// Wrong
import { Typography, Button } from '@mui/material';
<Typography variant="h3">{t('Name')}</Typography>

// Right
import { Button, Text } from '@filigran/design-system';
import { Dialog } from '@mui/material'; // fds:keep-mui no library dialog yet
```

### Colours, spacing, tokens

- No hardcoded `#hex` / `rgba()`: use `theme.palette.*` or `var(--…)` tokens. Never invent a token value; a colour with no token is a gap to report.
- `borderRadius` is `var(--radius-*)` or `theme.shape.borderRadius` (`'50%'` for a circle is fine). Gaps and padding use `theme.spacing()` or tokens. Font sizes use `theme.typography`. A fixed `width` / `height` is fine.
- Never `alpha()` / `darken()` / `lighten()` on a value that may be a token: it throws on `var(--…)`. Use `tint(colour, percent)` from `utils/tint.ts`. `alpha()` is fine on a value that is always a hex (theme palette, user branding).
- Never read a diluted `-transparency-NN` token.

```tsx
// Wrong
style={{ color: '#0fbcff', padding: 16, background: alpha('var(--primary)', 0.1) }}

// Right
const theme = useTheme();
style={{ color: theme.palette.primary.main, padding: theme.spacing(2), background: tint('var(--primary)', 10) }}
```

### Library components

- Name the variant/priority explicitly; check `icon` / `startIcon` / `label` / `children` against the signature (`IconButton` takes `icon={<Add />}`).
- Button: `contained` → `priority="primary"`, `outlined` → `"secondary"`, `text` → `"tertiary"`; `color="error|warning"` → `variant="destructive"`; EE / gradient → `variant="highlight"`; AI → `variant="ia"`. Footers: affirmative → primary, Cancel → `priority="secondary"`, irreversible (Delete) → `variant="destructive"`. A submit button says `type="submit"`.
- Sizes: default (36px) in page/list/detail headers, dialog and drawer headers/footers, bulk toolbars; `size="sm"` in list rows, forms, cards and `Paper` header rows.
- Navigation wraps the router `Link` / `<a>` (`asChild`); never `onClick={navigate}`.
- `IconButton` always has an `aria-label` (a `Tooltip` does not name it). `Badge` wraps the control, not the icon; dots carry `accessibleText`.
- Chip: tone via `severity`; `color` takes a hex only; `onDelete` needs `deleteLabel`; in a list cell add `maxWidth: '100%'`.
- Paper: `padding` only `0|8|16|24|32`; `title={undefined}`, never `''`. Only first-level page containers become `Paper`, never inside a tooltip, drawer, popover, menu or dialog. Convert `<Box sx>` to `<Paper style>` by changing the tag.

### Workaround comments

- Format: `// FDS-WORKAROUND: <summary> — remove when <condition> — see <upstream issue>`, one line per site.
- Only for a real library gap with a removal condition; other code gets a plain factual comment.

## Enterprise Edition

- Gate EE features with `useEnterpriseEdition().isValidated`; never read the license from settings by hand.

```tsx
// Wrong
const isEE = settings.platform_license?.license_is_validated;

// Right
const { isValidated } = useEnterpriseEdition();
```

## Forms

- Zod for validation, React Hook Form for state. Fields are the `*FieldController` components.
- Field `name` = the API JSON property name. Form values use the API `*Input` type with `zodImplement<Input>()`.
- A schema with translated messages is built in `useMemo` on `t`.
- A form with a `required` library field sets `noValidate`.
- A form in a `Drawer` submits through `handleSubmitWithoutPropagation`.
- Library field labels only (`SelectLabel`, `ComboboxLabel`); never a MUI `InputLabel` next to a library field.

## Permissions (CASL)

- Create/Edit: wrap with `<Can I={ACTIONS.MANAGE} a={SUBJECTS.X}>`. A new subject goes in `src/utils/permissions/types.ts`.

## i18n

- Every user-facing string goes through `t()`. Keys are the English text. Pass translated strings, not raw keys.
- Null-check backend strings before `t()`.
- A new or changed string gets its English key in `src/utils/lang/en.json`. Never edit the eight other language files.
- Reuse the product's existing terms ("marquage", not "balisage").

```tsx
// Wrong
<Text>Tenant name</Text>
<Text>{t(inject.inject_title)}</Text>

// Right
const { t } = useFormatter();
<Text>{t('Tenant name')}</Text>
<Text>{inject.inject_title ? t(inject.inject_title) : '-'}</Text>
```

## Data Loading

- An API list that can exceed 50 items is paginated.
- A `useEffect` that fetches data has a complete dependency array.
