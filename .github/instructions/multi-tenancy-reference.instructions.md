---
applyTo: "openaev-model/src/main/java/**/*.java,openaev-api/src/main/java/io/openaev/*.java,openaev-api/src/main/java/org/**,openaev-api/src/main/java/io/openaev/aop/**,openaev-api/src/main/java/io/openaev/api/**,openaev-api/src/main/java/io/openaev/authorisation/**,openaev-api/src/main/java/io/openaev/collectors/**,openaev-api/src/main/java/io/openaev/config/**,openaev-api/src/main/java/io/openaev/debug/**,openaev-api/src/main/java/io/openaev/diagnostics/**,openaev-api/src/main/java/io/openaev/ee/**,openaev-api/src/main/java/io/openaev/execution/**,openaev-api/src/main/java/io/openaev/executors/**,openaev-api/src/main/java/io/openaev/expectation/**,openaev-api/src/main/java/io/openaev/export/**,openaev-api/src/main/java/io/openaev/finding/**,openaev-api/src/main/java/io/openaev/health/**,openaev-api/src/main/java/io/openaev/healthcheck/**,openaev-api/src/main/java/io/openaev/helper/**,openaev-api/src/main/java/io/openaev/importer/**,openaev-api/src/main/java/io/openaev/injectors/**,openaev-api/src/main/java/io/openaev/integration/**,openaev-api/src/main/java/io/openaev/logging/**,openaev-api/src/main/java/io/openaev/notification/**,openaev-api/src/main/java/io/openaev/opencrq/**,openaev-api/src/main/java/io/openaev/opencti/**,openaev-api/src/main/java/io/openaev/output_processor/**,openaev-api/src/main/java/io/openaev/processor/**,openaev-api/src/main/java/io/openaev/ratelimit/**,openaev-api/src/main/java/io/openaev/rest/**,openaev-api/src/main/java/io/openaev/runner/**,openaev-api/src/main/java/io/openaev/scheduler/**,openaev-api/src/main/java/io/openaev/schema/**,openaev-api/src/main/java/io/openaev/search/**,openaev-api/src/main/java/io/openaev/secrets/**,openaev-api/src/main/java/io/openaev/security/**,openaev-api/src/main/java/io/openaev/service/**,openaev-api/src/main/java/io/openaev/sso/**,openaev-api/src/main/java/io/openaev/telemetry/**,openaev-api/src/main/java/io/openaev/tools/**,openaev-api/src/main/java/io/openaev/utils/**,openaev-api/src/main/java/io/openaev/xtm/**,openaev-api/src/main/java/io/openaev/xtmhub/**,openaev-api/src/main/java/io/openaev/xtmone/**"
excludeAgent: "code-review"
description: "Background on tenant isolation for coding agents: statement inspector, TxCtx, background scopes, events"
---

# Multi-Tenancy Reference

Background for the rules of `multi-tenancy.instructions.md`.

## Read Isolation: the Statement Inspector

Read isolation comes from `TenantStatementInspector` (`can_access_tenant`), scoped per transaction by a `TxCtx`
argument. It gates every tenant table of the schema, always, except the self-isolated tables of `TenantTables`;
no property turns a table off. The gated set is derived from the schema at startup, so a new tenant table is gated
from the day it exists.

| | Gated tenant table | Self-isolated table (reason in `TenantTables`) |
|---|---|---|
| Read isolation | SQL rewritten by the inspector | None ambient: every query names its tenant |
| Entrypoint requirement | `TxCtx` on every `@Transactional` entrypoint that reaches it | None |
| `find()` by primary key | Filtered | Not filtered |
| Native query | A FROM/JOIN shape the inspector accepts | Explicit `WHERE tenant_id` |
| Background writer | Runs in `TenantScopedTransaction` | Not required |

A missing `TxCtx` fails closed: no exception, an empty result. Example: an eager `@ManyToOne` on the gated
`executors` table returned null, so an Enterprise Edition license check never threw.

A bare `TxCtx` parameter is always safe to add: `TxCtxArgumentResolver` defaults to the caller's full authorized
tenant set when no `@RequireTenantSelector` is present.

## Background Threads

On an HTTP request `TxCtxArgumentResolver` resolves the `TxCtx` and `TenantInterceptor` checks that the caller
belongs to the tenant of the path. Nothing resolves a `TxCtx` on a Quartz job, a queue consumer, an `@Async` task
or a `parallelStream` worker, so a background entry point opens a transaction scoped to the tenant of what it
handles (`tenantScopedJobRunner.runInTenant`). The runner sets the transaction scope only:

- A persist that names no tenant fails on `tenant_id NOT NULL`. A native `INSERT` lists `tenant_id`, because
  several legacy tenant columns default to the default tenant.
- A write that resolves its references in the wrong tenant fails nowhere: check every reader it reaches takes the
  tenant of its row or a `TxCtx`.
- Off a request, a `BaseEvent` takes the tenant its transaction scope pins (`TransactionTenantScope.pinnedTenant()`).
  Only a scope of exactly one tenant pins it; with several (`allTenants()`, `forTenants(...)`) the event takes the
  tenant column of its row. An event with no tenant reaches no stream consumer. The stream needs it for the markings
  of a row with no tenant column (an expectation, a status) and for user fields; the notification engine needs it
  for the deletion of a grant-managed root.

A green `findById` proves nothing about scoping on a self-isolated table. A cross-tenant read goes through
`TenantScopedTransaction` with an explicit scope; a cross-tenant sweep sets the tenant explicitly on anything it
writes.
