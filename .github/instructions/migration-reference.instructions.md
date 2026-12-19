---
applyTo: "openaev-api/src/main/java/io/openaev/migration/**"
excludeAgent: "code-review"
description: "Background for coding agents on large-table data migrations (ADR-023)"
---

# Migration Reference

## Why batching alone fails

Primary-key-order batches on a table with random (UUID) primary keys scatter each batch across the whole
table and turn a periodic `VACUUM` into a near-full-table rescan, which can fill the WAL disk.

## How rule 5 is checked

`DataMigrationWalPacingArchTest` fails the build on a Java migration that
rewrites a growing table (`UPDATE`, `DELETE FROM`, `INSERT ... SELECT`, a column type change, a
rewriting `ADD COLUMN`, `VACUUM FULL`, `CLUSTER`) and does not call `WalLagPacer.start` and
`await`. Each table a migration rewrites is classed `growing` or `bounded`, with a reason, in
`data-migration-table-sizes.txt`: add the line for a table that is not there. A migration that
cannot pace is a line of `data-migration-wal-pacing-baseline.txt` with the bound on the rows it
writes (`bounded`); `released` lines are the migrations shipped before the rule. The baseline only
shrinks: a line leaves when its migration paces, and `BASELINE_SIZE` goes down in the same change.
