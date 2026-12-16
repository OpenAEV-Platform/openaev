---
applyTo: "openaev-model/src/main/java/**/*.java,openaev-api/src/main/java/io/openaev/*.java,openaev-api/src/main/java/org/**,openaev-api/src/main/java/io/openaev/aop/**,openaev-api/src/main/java/io/openaev/api/**,openaev-api/src/main/java/io/openaev/authorisation/**,openaev-api/src/main/java/io/openaev/collectors/**,openaev-api/src/main/java/io/openaev/config/**,openaev-api/src/main/java/io/openaev/debug/**,openaev-api/src/main/java/io/openaev/diagnostics/**,openaev-api/src/main/java/io/openaev/ee/**,openaev-api/src/main/java/io/openaev/execution/**,openaev-api/src/main/java/io/openaev/executors/**,openaev-api/src/main/java/io/openaev/expectation/**,openaev-api/src/main/java/io/openaev/export/**,openaev-api/src/main/java/io/openaev/finding/**,openaev-api/src/main/java/io/openaev/health/**,openaev-api/src/main/java/io/openaev/healthcheck/**,openaev-api/src/main/java/io/openaev/helper/**,openaev-api/src/main/java/io/openaev/importer/**,openaev-api/src/main/java/io/openaev/injectors/**,openaev-api/src/main/java/io/openaev/integration/**,openaev-api/src/main/java/io/openaev/logging/**,openaev-api/src/main/java/io/openaev/notification/**,openaev-api/src/main/java/io/openaev/opencrq/**,openaev-api/src/main/java/io/openaev/opencti/**,openaev-api/src/main/java/io/openaev/output_processor/**,openaev-api/src/main/java/io/openaev/processor/**,openaev-api/src/main/java/io/openaev/ratelimit/**,openaev-api/src/main/java/io/openaev/rest/**,openaev-api/src/main/java/io/openaev/runner/**,openaev-api/src/main/java/io/openaev/scheduler/**,openaev-api/src/main/java/io/openaev/schema/**,openaev-api/src/main/java/io/openaev/search/**,openaev-api/src/main/java/io/openaev/secrets/**,openaev-api/src/main/java/io/openaev/security/**,openaev-api/src/main/java/io/openaev/service/**,openaev-api/src/main/java/io/openaev/sso/**,openaev-api/src/main/java/io/openaev/telemetry/**,openaev-api/src/main/java/io/openaev/tools/**,openaev-api/src/main/java/io/openaev/utils/**,openaev-api/src/main/java/io/openaev/xtm/**,openaev-api/src/main/java/io/openaev/xtmhub/**,openaev-api/src/main/java/io/openaev/xtmone/**"
description: "Multi-tenancy rules: tenant isolation, dual-scope entities, TxCtx, background jobs"
---

# Multi-Tenancy Rules

## Entity Scoping

| Tenant-scoped | Platform-level | Dual-scope (Settings, User, Role, Group) |
|---------------|----------------|------------------------------------------|
| `TenantBase` + `ModelBaseListener` | `Base` + `ModelBaseListener` | `DualScopeBase` + `ModelBaseListener` |
| `tenant_id NOT NULL` | No `tenant_id` | `tenant_id` **NULLABLE** |
| Unique: composite `(field, tenant_id)` | Simple unique | Partial unique indexes |
| Single service + single API | Single service + single API | A platform service and a tenant service, two APIs |

## Dual-Scope Entities

- Entity implements `DualScopeBase` (`@Nullable getTenant()` / `setTenant()`).
- Repository keeps generic JPA methods (`findByKey()`, `findAll()`) and adds platform methods
  (`findByKeyAndTenantIsNull()`, `findAllByTenantIsNull()`) and tenant methods (`findByTenantIdAndKey()`,
  `findAllByTenantId()`).
- Tenant first: `TxCtx` or `tenantId` is the first parameter and comes first in a derived query name.
- A platform service uses the `*TenantIsNull` methods and never receives a tenant id; a tenant service uses the
  `*TenantId` methods and always receives one. Example pair: `PlatformSettingsService` / `TenantSettingsService`.
  Exception: User has `TenantUserService` but no platform user service; its platform API uses `UserService`.
- Two APIs: `/api/platform-{entities}` and `TENANT_PREFIX + "/{entities}"`.
- Never an unscoped `findAll()` from a platform or tenant service.

## Rules

1. Never declare a Hibernate `@Filter` or call `enableFilter` / `disableFilter` / `getEnabledFilter`:
   `TenantFilterRemovedArchTest` fails the build. Reads are scoped by `TenantStatementInspector`.
2. A native `@Query` or JPQL on a self-isolated table (`TenantTables.SELF_ISOLATED_TABLES`) always has
   `WHERE tenant_id = :tenantId`.
3. A native query on any other tenant table needs no `WHERE tenant_id`, but its FROM/JOIN shape must be one
   that `TenantStatementInspectorTest` covers; an unknown shape fails with `TENANT_FILTERING_REFUSED`.
4. Every `@Transactional` entrypoint whose call graph reaches a gated tenant table (directly, through another
   service, or through an association) declares a `TxCtx` parameter and is listed in
   `TenantScopedEntrypointsTxCtxArchTest`. A missing `TxCtx` returns empty results with no error. Walk the
   whole call graph up to every `@RestController` method, not one hop.
5. A write names its tenant: the tenant of the owning row, resolved in the API layer and passed as an argument.
   Services never resolve the tenant themselves.
6. Never return `tenant_id` in an API response: `@JsonIgnore` on the tenant relation.
7. Unique constraints on a tenant-scoped entity are composite `(field, tenant_id)`.
8. A join on an id that repeats across tenants (composite unique index with `tenant_id`) constrains both
   sides to the same tenant: the id alone is not a tenant boundary. `SharedTenantKeyJoinArchTest` fails the
   build; keys in `shared-tenant-keys.txt`, reasoned exceptions in `shared-tenant-key-join-waivers.txt`, whose
   `reaches-active-table:` reasons are checked against the gated tables.
9. A new endpoint on tenant-scoped data is mapped under `TENANT_PREFIX` only, never also on a short
   `/api/...` route: without the tenant in the URI, a write is ambiguous for a user in several tenants.
10. Ids named in a request body resolve with `findAllByIdInTenant(ids, tenantId)` (or
    `findAllByIdInAndTenantId`) and the tenant of the entity written; never `findAllById` or
    `getReferenceById`. Copy `TagRepository`. `LinkedIdResolutionArchTest` fails on a new tenant-less
    call; `linked-id-resolution-baseline.txt` pins the calls per method and only shrinks. A new tenant table's
    link sites resolve with the tenant in the change that adds it. The guard misses `findById` on a body id,
    generic helpers, `SecurityPlatformRepository.findAllByIds`, `AiTargetRepository.findAiTargetsByIds`,
    `InjectorContractRepository.findAllByIdOrExternalIdIn`, `deleteAllById`, `findAll(Specification)` and
    `entityManager.find`: check them by reading.
11. A cache key includes the tenant id.
12. Background work (Quartz job, queue consumer, `@Async`, `parallelStream`) runs inside
    `tenantScopedJobRunner.runInTenant(tenantId, ...)` or `TenantScopedTransaction`; without it a gated read
    returns no rows.
13. Background work names the tenant of every row it writes, from the owning row or its parent
    (`ParentTenant.inherit`); never a default tenant. Every reader it reaches takes the tenant of its row or a
    `TxCtx`.
14. A background write of a row with no tenant column runs in a one-tenant scope (`runInTenant`,
    `TxCtx.forTenant`) so its entity events carry that tenant.
15. No thread-local tenant and no `#tenantContext` SpEL in a `@Query` (`ThreadLocalFieldsArchTest`,
    `TenantSpelExtensionRemovedArchTest`).

## Examples

```java
// Wrong: ids from the request body resolved without the tenant
tagRepository.findAllById(input.tagIds());
// Right
tagRepository.findAllByIdInTenant(input.tagIds(), tenantId);
```

```java
// Wrong: entrypoint reaches a gated table without TxCtx (silently empty)
public Exercise changeExerciseStatus(ExerciseStatus status, String exerciseId) { ... }
// Right
public Exercise changeExerciseStatus(TxCtx ctx, ExerciseStatus status, String exerciseId) { ... }
```

```java
// Wrong: job reads gated tables outside a tenant scope
void execute() { work(); }
// Right
void execute() { tenantScopedJobRunner.runInTenant(tenantId, () -> work()); }
```
