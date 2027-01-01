# Multi-tenancy

> Source: [Notion — Multi-tenancy](https://app.notion.com/p/3258fce17f2a80bbb58bcf5d89c3d911) · Area: Back-end · Status: Mandatory

The multi-tenancy feature adds new concepts to OpenAEV. Every software engineer must know them before coding any feature, bug fix or task.

For background, read the Notion page "OAEV Multi tenancy [EE]" and the multi-tenancy technical presentation shared with the OpenAEV team.

## Platform and tenant aspects

Multi-tenancy splits the OpenAEV platform into two aspects:

- **Tenant aspect:** all the data that customizes the platform for an MSSP customer. Examples: injects, exercises, players, teams, endpoints, kill chain phases and the catalog.
- **Platform aspect:** the attributes shared across tenants. Examples: global settings and users.

## Technical concepts

- **`TenantContext`:** when an API is called, this class stores the current tenant sent by the front end on the current thread. The back end can then read the current tenant from anywhere in the same context or thread. With the extension and the property, a SQL string query can read the current tenant directly.
- **`TenantBaseListener`:** saves the tenant automatically on Java model classes that use the `@EntityListeners` annotation and the `TenantBase` class.
- **`tenantFilter`:** set this attribute on a Java model class to filter every Hibernate query on it by the tenant context. The filtering is done by the `HibernateFilterTransactionAspect` class. It covers all queries except native queries and the Hibernate `findById` query.

## When to implement the tenant

- When you create a new table, ask whether it holds tenant data or platform data.
- When you create or update a SQL query, ask whether it handles the tenant.
- When you create a migration, be careful: it may need to handle a tenant.
- Automatic save or filtering is not always the right way to handle the tenant. For example, an inject saves its findings automatically. That code does not run in an API context or thread, so the saved tenant must come from the inject.
- Think about the tenant every time you implement a new feature.

## Examples

The source page shows these cases as code screenshots:

- Add the tenant or tenant ID to a model, with automatic filtering and saving.
- Add the tenant to native queries. The first query must set the tenant explicitly; the second uses the automatic tenant context.
- On the `Tag` model, the filter adds the tenant ID automatically, so nothing else is needed.

## Tenant-scoped code

### API layer

In the `{Entity}ApiTest` test class, add a nested class named `TenantIsolation`. Follow the AI skill.

### Repository class

- Methods like `findAllBy…` that run inside a transaction get tenant filtering through `@Filter`.
- Add a `findByIdAndTenantId` method to the repository class. The service class uses it for custom logic and to retrieve the object.
- Add an `existsByIdAndTenantId` method to the repository class. The service class uses it to check that an object belongs to the tenant.

## Background jobs and tenant-scoped services

### Context

Service methods such as `scenarioService.scenario(id)` now enforce tenant isolation by calling `findByIdAndTenantId(id, TenantContext.getCurrentTenant())`.

`TenantInterceptor` sets `TenantContext` automatically for HTTP requests. `TenantContext` is **not available** in:

- Scheduled jobs (`@Scheduled`, Quartz)
- `TaskScheduler` / `ThreadPoolTaskExecutor` threads
- Spring `@EventListener` methods triggered from background threads
- RabbitMQ consumers
- `@Async` methods

### Guidelines

1. **Never call tenant-scoped service methods from background jobs** unless you set the tenant context explicitly or pass the tenant ID.
2. **Prefer passing entities or tenant IDs in the event or message payload** over re-fetching them from a service that needs `TenantContext`.

   ```java
   // Bad: TenantContext is null in a background thread
   Scenario scenario = scenarioService.scenario(scenarioId);
   // Good: use the entity that is already loaded
   Scenario scenario = exercise.getScenario();
   // Good: pass tenantId explicitly if a re-fetch is needed
   Scenario scenario = scenarioService.scenario(scenarioId, tenantId);
   ```

3. **When you design new service methods**, document whether they need `TenantContext`. Also provide an overload that takes an explicit `tenantId` parameter for callers in background jobs.

## Open items

The source page lists these topics as TODO:

- Dependency manager
- Init datapack default tenant
- Selector and URL
- `findById` and cross-tenant tests
- Stream API
- Jobs: disable filter

## Questions

If you have questions, ask the Vertical 3 team.
