---
name: review-migration
description: >-
  Flyway migration review procedure for OpenAEV: naming, class structure, idempotency, tenant
  isolation, data safety, Elasticsearch reindex. Use when reviewing or modifying a file under
  openaev-api/src/main/java/io/openaev/migration/.
---

# Review Migration

## Step 1 — Identify migrations in this PR

```bash
git diff --name-only HEAD~1 | grep "migration"
```

If no migration files are changed: skip this skill entirely.
If migrations are present: review each one following the steps below.

## Step 2 — Verify naming format and uniqueness

```bash
# List the last 10 migrations to verify naming format consistency
ls openaev-api/src/main/java/io/openaev/migration/ | sort | tail -10
```

Verify for each new migration:
- ☐ Name follows [migration.instructions.md](../../../.github/instructions/migration.instructions.md)
- ☐ Migration filename is unique
- ☐ No existing migration file was modified (Flyway checksums will break), unless it is the ADR-023 in-place-fix exception (step 6 covers it)

## Step 3 — Verify class structure

```bash
cat openaev-api/src/main/java/io/openaev/migration/V{major}_{yyyyMMddHHmmssSSS}__*.java
```

Verify:
- ☐ `@Component` annotation present
- ☐ `extends BaseJavaMigration`
- ☐ `migrate(Context context)` method implemented
- ☐ Uses `try (Statement statement = context.getConnection().createStatement())` pattern
- ☐ No Spring beans injected via `@Autowired` — Flyway runs before Spring context is fully ready

## Step 4 — Verify idempotency

Every DDL statement must be guarded:

| Statement | Required guard |
|---|---|
| `CREATE TABLE` | `CREATE TABLE IF NOT EXISTS` |
| `ADD COLUMN` | `ADD COLUMN IF NOT EXISTS` |
| `DROP TABLE` | `DROP TABLE IF EXISTS` |
| `DROP COLUMN` | `DROP COLUMN IF EXISTS` |
| `CREATE INDEX` | `CREATE INDEX IF NOT EXISTS` |
| `CREATE UNIQUE INDEX` | `CREATE UNIQUE INDEX IF NOT EXISTS` |

```bash
# Check for unguarded DDL
grep -n "CREATE TABLE\|ADD COLUMN\|DROP TABLE\|DROP COLUMN\|CREATE INDEX" \
  openaev-api/src/main/java/io/openaev/migration/V{major}_{yyyyMMddHHmmssSSS}__*.java | grep -v "IF NOT EXISTS\|IF EXISTS"
```

Any result = 🟠 HIGH — not idempotent, will fail on re-run.

## Step 5 — Verify tenant isolation

```bash
# Check if new tables include tenant_id
grep -n "CREATE TABLE\|tenant_id\|REFERENCES tenants\|ON DELETE CASCADE" \
  openaev-api/src/main/java/io/openaev/migration/V{major}_{yyyyMMddHHmmssSSS}__*.java
```

Cross-reference with the entity class:
```bash
# Find the entity to determine if it extends TenantBase
grep -rn "extends TenantBase" openaev-model/src/main/java/ --include="*.java" | grep -i "{EntityName}"
```

For tenant-scoped tables, verify:
- ☐ `tenant_id VARCHAR(255) NOT NULL` column
- ☐ `REFERENCES tenants(tenant_id) ON DELETE CASCADE`
- ☐ `CREATE INDEX IF NOT EXISTS ... ON {table}(tenant_id)`
- ☐ Unique constraints are composite: `UNIQUE (field, tenant_id)` — never `UNIQUE (field)` alone

## Step 6 — Verify data safety

```bash
# Check for NOT NULL columns without DEFAULT
grep -n "NOT NULL" openaev-api/src/main/java/io/openaev/migration/V{major}_{yyyyMMddHHmmssSSS}__*.java | grep -v "DEFAULT\|tenant_id\|id"
```

For each `NOT NULL` column on an existing (non-new) table:
- ☐ A `DEFAULT` value is provided, OR
- ☐ The table is new (no existing rows) — document this assumption in the review

```bash
# Check for DROP statements
grep -n "DROP TABLE\|DROP COLUMN" openaev-api/src/main/java/io/openaev/migration/V{major}_{yyyyMMddHHmmssSSS}__*.java
```

Any `DROP` without a prior deprecation migration = 🔴 CRITICAL.

```bash
# Check for large data migrations (UPDATE/INSERT without WHERE or LIMIT)
grep -n "UPDATE\|INSERT INTO\|DELETE FROM" openaev-api/src/main/java/io/openaev/migration/V{major}_{yyyyMMddHHmmssSSS}__*.java
```

On a small or catalog-sized table, batching in chunks of 1000 rows is enough. On a large table, follow
ADR-023 (`migration.instructions.md`, large backfills) instead:
- ☐ No primary-key-order batching on a random (UUID) primary key: it scatters each batch across the
  whole table
- ☐ No `VACUUM` call inside the migration
- ☐ Default shape is a physical walk by `ctid` page ranges, one committed transaction per range,
  paced against WAL archiving/replica lag. Compare against
  `V6_20261112060000000__Add_tenant_id_to_execution_traces.java`, the reference implementation
- ☐ The WAL is paced with `WalLagPacer` (`start` once, `await()` after each committed batch and after
  the last pass), not with a fixed pause. `DataMigrationWalPacingArchTest` fails the build on a
  growing table rewritten without it; check the migration's tables are classed in
  `data-migration-table-sizes.txt`, and that a new line of `data-migration-wal-pacing-baseline.txt`
  is a `bounded` line with the bound on the rows written (the baseline only shrinks)
- ☐ Index built `CONCURRENTLY`, constraint added `NOT VALID` then `VALIDATE CONSTRAINT`, after the
  backfill
- ☐ Every lock request (`ALTER TABLE`, `LOCK TABLE`) under a short `lock_timeout` with retry
- ☐ Every step resumable after a crash
- ☐ If a background-job fill with a later `NOT NULL` migration is used in place of the walk, the
  migration's Javadoc says why (startup delay unacceptable, or pacing against live traffic needed)
- ☐ The later `NOT NULL` migration of a background-job fill fills the rows left with no value itself
  (an upgrade can skip releases and run both migrations before the job starts)
- ☐ If an existing released migration is modified in place rather than replaced with a new one, it is
  only because it is dangerous and the new version reaches the same final state from any partial
  state the old one can leave (the ADR-023 exception to "never modify an existing migration")

## Step 7 — Verify the search index rebuild

```bash
# How the migration requests a rebuild, if it does
grep -n "indexing_status\|requestRefeedAtStartup\|requestReindexAtStartup" openaev-api/src/main/java/io/openaev/migration/V{major}_{yyyyMMddHHmmssSSS}__*.java
```

To determine if an entity is indexed, and under which model name (the `indexing_status_type`):
```bash
grep -rn "@Indexable(index" openaev-model/src/main/java/ | grep -i "{EntityName}"
```

If the migration changes data an indexed model reads, or how its documents are built:
- ☐ A rebuild is requested through one of the two patterns of `EsIndexingUtils`:
  - **re-feed in place** (documents only need rewriting): cursor moved back to epoch, keyset id
    cleared, guarded by `indexing_status_indexing_date < REINDEX_REQUESTED_THRESHOLD`, plus
    `EsIndexingUtils.requestRefeedAtStartup`;
  - **reset** (stale documents must disappear): `REINDEX_REQUESTED_CURSOR` sentinel upserted, plus
    `EsIndexingUtils.requestReindexAtStartup`.
- ☐ The pattern matches the need: a reset leaves dashboards incomplete until the rebuild ends, so it
  is only justified when documents must be dropped.
- ☐ No `DELETE FROM indexing_status`: during a rolling deploy, a pod still running re-creates the
  row before the new pod's boot check, so the wipe silently never happens.

A new field on an indexed model needs no rebuild: the engine drivers add it to the existing index at
boot. A re-feed is only needed if the existing documents must carry its value.

## Step 8 — Compile findings

Generate the Migration Review Summary following the output format
defined in `migration-reviewer.agent.md`.

Determine Rollout Safety verdict:
- **SAFE ✅**: idempotent, no data risk, tenant isolation correct
- **CONDITIONAL ⚠️**: minor issues that can be fixed without blocking
- **UNSAFE 🔴**: any CRITICAL finding — PR must not merge
