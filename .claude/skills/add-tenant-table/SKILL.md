---
name: add-tenant-table
description: >-
  Adds a tenant-scoped table to OpenAEV: entity, migration, scoped entrypoints, write
  attribution, the build-time guards that must know the table, and its two-tenant isolation
  test. Use when asked to add a table with a tenant_id column, or to give an existing table one.
  The statement inspector gates every tenant table from its first start, so this procedure
  carries what the gate needs from the code.
---

# Add a tenant table

The statement inspector gates every table that carries a `tenant_id` column, except the
self-isolated tables of `TenantTables`. The gated set is read from the schema at each start
(`TenantFilteringConfig.deriveFromSchema`), so the new table is gated as soon as its migration
has run. No property or list names it. Everything below is what the code has to do for a gated
table to work.

Read first: `docs/docs/development/tenant-isolation.md` and
`.github/instructions/multi-tenancy.instructions.md`.

## Hard rules

1. **Test first.** Write the two-tenant isolation test (step 7) and see it fail for the intended
   reason before the production code. Then break the behaviour a second way, on a different line,
   and see a test fail again.
2. **No Hibernate `@Filter`**, no `enableFilter` call. `TenantFilterRemovedArchTest` fails the build.
3. **Background code opens its transaction through `TenantScopedTransaction`**, never
   `@Transactional` or a hand-built `TransactionTemplate`.
4. **A self-isolated table needs a written reason** in `TenantTables`. It then has no ambient
   isolation: every query on it carries `WHERE tenant_id = :tenantId`. Prefer a gated table.

## Steps

1. **Entity.** Extend `TenantBase` (strict, `tenant_id NOT NULL`) or implement `DualScopeBase`
   (nullable `tenant_id`, see the dual-scope rules). Declare the tenant relation `@JsonIgnore`.
   A business key is unique per tenant: composite `(field, tenant_id)`.
2. **Migration.** Follow the `add-migration` skill: `tenant_id VARCHAR(255)`, `NOT NULL` for a strict
   table and nullable for a dual-scope one (a platform row has no tenant; `TenantFilteringConfigTest`
   checks the entity family against the column), the foreign key to `tenants(tenant_id)` with
   `ON DELETE CASCADE`, an index on `tenant_id`, and the composite unique constraint. A join table with no entity also carries its `tenant_id`.
3. **Scope every entrypoint.** Each `@Transactional` entrypoint whose call graph reaches the table
   (directly, through another service or through an association) declares a `TxCtx` parameter.
   A missing one reads zero rows without an error. Register the endpoints in
   `TX_SCOPED_ENTRYPOINTS` of `TenantScopedEntrypointsTxCtxArchTest`. Map a new tenant-scoped
   endpoint under `TENANT_PREFIX` only. An endpoint that creates a row resolves its write tenant
   with `TenantWriteScopeResolver` and needs `@RequireTenantSelector` on its `TxCtx` when a caller
   can belong to several tenants.
4. **Name the tenant of every write.** A persist names the tenant of the owning row or the write
   scope. A native `INSERT` lists `tenant_id`. Ids named in a request body resolve with the
   tenant of the entity written (`findAllByIdInTenant`); `LinkedIdResolutionArchTest` checks it.
5. **Background paths.** A job, consumer, `@Async` task or startup task that reads or writes the
   table runs inside `TenantScopedTransaction` or `TenantScopedJobRunner`, with the tenant of what
   it handles. `BackgroundEntrypointTenantScopeArchTest` lists the entry points; a line of
   `background-guard-baseline.txt` needs a written reason.
6. **Native queries.** On a gated table the query needs a FROM/JOIN shape that
   `TenantStatementInspector` accepts (`TenantStatementInspectorTest`); an unsupported shape fails
   closed with `TENANT_FILTERING_REFUSED`. Name no CTE or alias after a gated table. A key that
   repeats across tenants and is used in a join constrains both sides to the same tenant
   (`SharedTenantKeyJoinArchTest`, `shared-tenant-keys.txt`, `SharedTenantKeySchemaCrossCheckTest`).
7. **Isolation test.** Follow the `add-test` skill's `TENANT_ISOLATION.md`: a class marked
   `@CoversTenantIsolation("<table>")`, on the real stack, with two tenants, asserting a
   cross-tenant refusal on the table. `TenantIsolationCoverageArchTest` fails the build for a
   gated table with none.
8. **Guards that must know the table.**
   - `TenantActiveTableAccessArchTest`: add the table to `GUARDED_TABLES` and review the
     repository and association accessors, with an allowlist of the classes that may reach it.
     `every_active_table_is_guarded` fails otherwise.
   - `tenant-strict-tables-missed-by-entity-scan.txt`: a line for a `tenant_id NOT NULL` table
     that has no entity, or an entity with none of the tenant marker interfaces.
     `TenantFilteringConfigTest` compares the file with the live schema.
9. **Lazy collections.** A lazy association into the table that a controller serializes is read
   after the transaction commits, with no scope, and comes back empty. Fetch it with a join fetch
   or initialize it inside the scope, and never rebuild a collection from a request payload when
   its current value is read that way. `lazy-after-commit-baseline.txt` lists the known sites.

## Query and transaction shapes that break once a table is gated

The isolation test does not catch these: they pass in CI and fail on real data.

- **`GROUP BY` on the primary key.** The inspector wraps a gated table as `(SELECT * FROM ...)`, and
  PostgreSQL accepts ungrouped columns only when the `GROUP BY` covers a base table's primary key.
  A query that groups on `id` and selects other columns of the table becomes invalid SQL (a 500).
  List every projected, non-aggregated column in the `GROUP BY`. Find them with
  `grep -n "groupBy(\|GROUP BY"` over the code that reaches the table.
- **Pick the fetch by cardinality.** For a collection (`@OneToMany`, `@ManyToMany`), a row of another
  tenant drops out of the list: `Hibernate.initialize` inside the scope is safe. For a required
  `@ManyToOne` or `@OneToOne` with no `@NotFound`, a target out of scope throws
  `EntityNotFoundException` at initialization: use `JOIN FETCH` in the query that loads the owner,
  which drops the owner row cleanly. Adding `@NotFound(IGNORE)` makes the association eager for
  every caller; treat it as a mapping change.
- **Computed getters.** A `@JsonProperty` method with no column that walks a relation into the table
  (model: `Inject#getType()`) reads it on every serialization, and none of the accessor greps
  find it. List those getters, then every mapper and response that carries them.
- **A handled error across an inner `@Transactional`.** The controller transaction carries the
  scope. If an exception escapes an inner `@Transactional` method and the controller catches it
  and answers with a success status, the transaction is rollback-only and the commit throws
  `UnexpectedRollbackException`: a 500 that a queue-backed caller retries without end. Fix the inner
  boundary: `noRollbackFor` or a narrower `rollbackFor` on the inner method, or validate before
  anything writes. The outer `@Transactional` stays: it is the tenant scope.

## Run

Run the isolation test, `TenantScopedEntrypointsTxCtxArchTest`, `TenantActiveTableAccessArchTest`,
`TenantIsolationCoverageArchTest`, `BackgroundEntrypointTenantScopeArchTest` and the test classes
of every service and API you touched. Run `mvn -B -ntp spotless:apply` on the whole reactor.
