---
applyTo: "openaev-model/src/main/java/**/model/**,openaev-model/src/main/java/**/repository/**,**/migration/**,**/application.sql"
description: "Database conventions: schema naming, Flyway migrations, PostgreSQL, tenant isolation"
---

# Database Conventions

## Schema Naming

- Table: `snake_case_plural` (e.g. `platform_groups`)
- Column: `{entity_singular}_{field}` (e.g. `group_name`)
- ID column: `{entity_singular}_id`
- FK to tenant: `tenant_id VARCHAR(255)` — `NOT NULL` for tenant-only entities, **`NULLABLE`** for dual-scope entities (Settings, User, Role, Group) + `ON DELETE CASCADE`
- Always add index on `tenant_id` for tenant-scoped and dual-scope tables
- Join tables: `{table1}_{table2}` with composite PK + FKs `ON DELETE CASCADE`
- **Every FK column must have a supporting index** (for composite FKs, index the same column set). PostgreSQL does not index FK columns automatically, and `ON DELETE CASCADE`/`SET NULL` checks run **once per deleted parent row** — an unindexed FK turns each parent delete into a full sequential scan of the child table

## Business Keys & Unique Constraints

- Use `@BusinessId` annotation on fields that serve as natural/business keys (e.g. `tag_name`, `domain_external_id`, `attack_pattern_external_id`)
- **Single-tenant context**: `@Column(unique = true)` or `@Table(uniqueConstraints = ...)` is sufficient
- **Multi-tenant context**: unique constraints MUST be **tenant-scoped** — use composite unique constraints:
  ```sql
  ALTER TABLE tags ADD CONSTRAINT uk_tags_name_tenant UNIQUE (tag_name, tenant_id);
  ```
- Never use a global `unique = true` on a business key in a tenant-scoped entity — two tenants must be able to have the same tag name, domain, etc.
- When migrating existing `unique = true` to multi-tenancy: drop the old constraint, create a composite one with `tenant_id`

## Flyway Migrations

- Java-based, in `io.openaev.migration`; name: see migration.instructions.md › Naming Convention
- Extends `BaseJavaMigration`, annotated `@Component`
- Use `context.getConnection().createStatement()` for raw SQL
- Batch a data change over 1000 rows: `statement.addBatch(...)` then `statement.executeBatch()`. On a large table, follow ADR-023 (`migration.instructions.md` rule 5), not a plain primary-key-order batch loop
- Default tenant UUID: `2cffad3a-0001-4078-b0e2-ef74274022c3`
- For a search index rebuild: re-feed in place or reset with the sentinel, never `DELETE FROM indexing_status` (see rule 6 of `migration.instructions.md`)

## Multi-tenancy

- A tenant-scoped row names its tenant on every insert. A native `INSERT` lists `tenant_id`: several legacy tenant columns default to the default tenant, and an `INSERT` that omits the column lands there
- Dual-scope tables (Settings, User, Role, Group): one table, `tenant_id` `NULL` = platform, non-null = tenant

```sql
-- Wrong
INSERT INTO tags (tag_id, tag_name) VALUES (?, ?);
-- Right
INSERT INTO tags (tag_id, tag_name, tenant_id) VALUES (?, ?, ?);
```

## Audit Timestamps

- Entities with `created_at` / `updated_at` must implement `Auditable` and register `AuditableListener`
- Do **not** use Hibernate-specific `@CreationTimestamp` / `@UpdateTimestamp`
- `AuditableListener` auto-sets `createdAt` on `@PrePersist` and refreshes `updatedAt` on `@PreUpdate`
- Mark `created_at` column with `updatable = false`
