# Design System

> Source: [Notion — Design System](https://app.notion.com/p/2538fce17f2a80198c79fbd2e39d2597) · Area: Front-end · Status: Mandatory · Decided: 2025-08-18

## UI best practices

### Common components

Decision made on 2025-08-18.

Always favor the available **common** components (`Dialog`, `Field`, etc.) and the components of the **Filigran Design System** (`@filigran/design-system`: `Button`, `Input`, `Select`, etc.) to ensure visual and functional consistency across the application.

Use MUI only when neither offers an equivalent (see [MUI](frontend-mui.md)).

### Design rules for buttons

Decision made on 2025-08-18.

| Action | Button variant |
| --- | --- |
| Create | `secondary` |
| Update | `secondary` |
| Cancel | `primary` |
| Delete | `secondary` or `error` |

Illustrative screenshots are available in the source page.
