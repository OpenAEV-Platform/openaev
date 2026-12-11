# Package Structure

> Source: [Notion — Package Structure](https://app.notion.com/p/1c48fce17f2a80f09079f83ad5d37b4a) · Area: Back-end · Status: Mandatory · Decided: 2025-08-07

The backend code follows a **layer-based package structure**.

> **Naming convention:** use snake_case for all package names (decision made on 2025-08-07).

## Example

```text
io.openbas
    /config        # configuration classes
    /security      # Spring Security configs
    /injectors     # business logic injectors
    /collectors    # data collectors

    /services
        /scenario
            ScenarioService

    /api
        /scenario
            ScenarioApi
            /dto
                ScenarioInput
                ScenarioOutput
```

## Observations

- The Framework and Model (repositories) modules still exist.
