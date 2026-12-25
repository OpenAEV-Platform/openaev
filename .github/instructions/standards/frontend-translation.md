# Translation

> Source: [Notion — Translation](https://app.notion.com/p/1c48fce17f2a803c9ba2ee3a333ae64b) · Area: Front-end · Status: Mandatory

## Translate static strings where they are written

As a rule of thumb, call the `useFormatter` translation hook (`t`) as soon as you use a static string in code, i.e. anything that is in the locale files (e.g. `Localization.js`, soon split into several files).

Do not pass a string as-is to be translated elsewhere in the code: it is not clear where, when or even *if* that will happen.

Don't:

```tsx
<MyComponent label={'static string'} />

const MyComponent = ({ label: string }) => {
  return (
    <span>{t(label)}</span>
  );
};
```

Do:

```tsx
<MyComponent label={t('static string')} />

const MyComponent = ({ label: string }) => {
  return (
    <span>{label}</span>
  );
};
```

## Translate back-end strings where they are passed

The same rule applies to strings coming from the back end: as soon as you pass a string from a fetched object to a component, call the translation hook. Do not pass it as-is to be translated (if ever) further up the stack.

> [!NOTE]
> Back-end strings need a null check (not shown below): the translator currently crashes on `null` or `undefined` strings.

Don't:

```tsx
const { obj_from_backend } = useHelper((helper: SomeHelper) => {
  obj_from_backend: helper.getObjectFromBackend()
});

<MyComponent label={obj_from_backend.label} />

const MyComponent = ({ label: string }) => {
  return (
    <span>{t(label)}</span>
  );
};
```

Do:

```tsx
const { obj_from_backend } = useHelper((helper: SomeHelper) => {
  obj_from_backend: helper.getObjectFromBackend()
});

<MyComponent label={t(obj_from_backend.label)} />

const MyComponent = ({ label: string }) => {
  return (
    <span>{label}</span>
  );
};
```
