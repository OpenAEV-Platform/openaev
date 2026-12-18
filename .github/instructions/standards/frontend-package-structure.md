# Package Structure

> Source: [Notion — Package Structure](https://app.notion.com/p/1c48fce17f2a80a6b52ddcc50402cd8e) · Area: Front-end · Status: Mandatory

## Code structure

Organize the codebase **by feature or domain**, with `snake_case` folder names for consistency and clarity.

```text
src
   /actions          # requests and store management by feature
   /admin/components # admin UI components by page
      /teams
   /components       # common components
   /admin/public     # public UI components by page
   /utils
      /hooks         # utility hooks
```

- `/actions`: requests and store management, by feature.
- `/admin/components`: admin UI components, organized by page.
- `/components`: common, reusable components.
- `/admin/public`: public UI components, organized by page.
- `/utils`: utility files and hooks.

## `/actions`: split by behavior

Decision made on 2025-08-20.

One folder per *feature*; inside it, one file per *behavior*:

- **`-action.ts`**: **API calls** (CRUD, search, etc.).
- **`-helper.ts|d.ts`**: access to the **store** (selectors, map access, read helpers).
- **`-schema.ts`**: **normalization schemas** and entity keys for the store.

```text
src
└─ actions
   ├─ phishing
   │  ├─ phishing-action.ts      # API calls for phishing landing pages and email templates
   │  ├─ phishing-helper.d.ts    # contract of the helpers connected to the store
   │  └─ phishing-schema.ts      # normalizr schemas + idAttribute
   └─ tags
      └─ ...
```

`phishing-action.ts` (landing pages part). Endpoint paths follow the [RESTful API](backend-restful-api.md) rules: lowercase, words split with hyphens.

```ts
const LANDING_PAGES_URI = '/api/phishing/landing-pages';

export const addPhishingLandingPage = (data: unknown) => (dispatch: Dispatch) => {
  return postReferential(phishingLandingPage, LANDING_PAGES_URI, data)(dispatch);
};

export const updatePhishingLandingPage = (landingPageId: string, data: unknown) => (dispatch: Dispatch) => {
  return putReferential(phishingLandingPage, `${LANDING_PAGES_URI}/${landingPageId}`, data)(dispatch);
};
```

`phishing-helper.d.ts`:

```ts
export interface PhishingLandingPagesHelper {
  getPhishingLandingPage: (landingPageId: PhishingLandingPage['phishing_landing_page_id']) => PhishingLandingPage;
  getPhishingLandingPagesMap: () => Record<string, PhishingLandingPage>;
  getPhishingLandingPages: () => PhishingLandingPage[];
}
```

`phishing-schema.ts`:

```ts
export const phishingLandingPage = new schema.Entity(
  'phishinglandingpages',
  {},
  { idAttribute: 'phishing_landing_page_id' },
);
export const arrayOfPhishingLandingPages = new schema.Array(phishingLandingPage);
```

## Component structure

- **Style**: styling files.
- **Interface**: TypeScript interfaces and types.
- **Component**: the core React component logic, such as standard hooks (`useState`, etc.).

## UI component architecture: Atomic Design

Adopt the [Atomic Design methodology](https://bradfrost.com/blog/post/atomic-web-design/) for a better hierarchy and scalability.

| Level | Example components |
| --- | --- |
| **Atom** | `Button`, `TextField`, `Icon` |
| **Molecule** | `FormField`, `LabeledInputGroup` |
| **Organism** | `LoginForm`, `SidebarMenu` |
| **Template** | `DashboardLayout`, `FormPageTemplate` |
| **Page** | `DashboardPage`, `PoliciesPage` |

## Form component structure

Create atomic form fields integrated with React Hook Form:

- For each field type (e.g. `DateTimePickerField`, `TextField`), create a component that uses React Hook Form hooks and renders the common or Filigran Design System field. Use a MUI field only when no such field exists (see [Design System](frontend-design-system.md)).
- The Policies form is a good example of this approach.
