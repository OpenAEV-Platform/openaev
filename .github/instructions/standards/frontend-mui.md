# MUI (Material-UI)

> Source: [Notion — MUI (Material-UI)](https://app.notion.com/p/1c48fce17f2a80f9bdadcabda34504ad) · Area: Front-end · Status: Mandatory

## Layout

- **Avoid layout with MUI components** such as `Box`, `Grid`, etc.
- **Prefer native HTML tags** (`div`, `section`, `header`, etc.) for the layout structure.

This improves readability, performance and semantic structure.

## Use MUI components with intention

- Use the common components and the Filigran Design System first (see [Design System](frontend-design-system.md)).
- Use **MUI components** only when neither offers an equivalent (e.g. `Dialog`).
- Do not overuse them for simple UI elements that HTML can cover.

## Styling with `sx`, not `makeStyles`

- Use the `sx` prop to style components.
- Do not use the legacy `makeStyles` or `withStyles`.

See the official MUI styling guide.
