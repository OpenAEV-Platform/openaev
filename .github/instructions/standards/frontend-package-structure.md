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
   ├─ asset_groups
   │  ├─ assetgroup-action.ts    # API calls for asset_groups
   │  ├─ assetgroup-helper.d.ts  # contract of the helpers connected to the store
   │  └─ assetgroup-schema.ts    # normalizr schema + idAttribute
   └─ assets
      └─ ...
```

`assetgroup-action.ts`:

```ts
const ASSET_GROUP_URI = '/api/asset_groups';

export const addAssetGroup = (data: AssetGroupInput) => (dispatch: Dispatch) => {
  return postReferential(assetGroup, ASSET_GROUP_URI, data)(dispatch);
};

export const updateAssetGroup = (
  assetGroupId: AssetGroup['asset_group_id'],
  data: AssetGroupInput,
) => (dispatch: Dispatch) => {
  const uri = `${ASSET_GROUP_URI}/${assetGroupId}`;
  return putReferential(assetGroup, uri, data)(dispatch);
};
```

`assetgroup-helper.d.ts`:

```ts
export interface AssetGroupsHelper {
  getAssetGroups: () => AssetGroup[];
  getAssetGroupMaps: () => Record<string, AssetGroup>;
  getAssetGroup: (assetGroupId: string) => AssetGroup | undefined;
}
```

`assetgroup-schema.ts`:

```ts
export const assetGroup = new schema.Entity(
  'asset_groups',
  {},
  { idAttribute: 'asset_group_id' },
);
export const arrayOfAssetGroups = new schema.Array(assetGroup);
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

- For each field type (e.g. `DateTimePickerField`, `TextField`), create a component that uses MUI fields and React Hook Form hooks.
- The Policies form is a good example of this approach.
