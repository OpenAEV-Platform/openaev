# Fix #10541 — One marking definition per type and order: Technical Design

**Issue**: https://github.com/OpenAEV-Platform/openaev/issues/10541

**Type**: Full Stack (mostly backend)

**Estimation**: [ **S** ]

**Builds on**: [Task 1 — Create & Manage marking](../task1/marking-definitions-create-manage-plan.md) (#7651),
[ADR-009](../../../adr/ADR-009-marking-based-access-control.md) (clearance is cumulative by order, per type)

---

# 📋 Context

Clearance is computed per type from the order: holding `TLP:AMBER` (order 3) clears every `TLP` definition of
order ≤ 3 (`MarkingScopeResolver`). Two definitions of one type with the same order are therefore the **same
clearance level**, but they look like two different markings to users. The issue asks to refuse that. Task 1
allowed it, so its non-unique index `idx_marking_definitions_type_order_tenant` becomes unique here.

What exists today and is kept as is:

| Rule | Where |
|---|---|
| `(type, definition)` unique per tenant, case-insensitive | `validateUniqueOrThrow` in `MarkingDefinitionService` + unique index `idx_marking_definitions_type_definition_tenant_uq` |
| type and definition normalized (trim + upper case) on write | `MarkingDefinitionNormalizer` |
| order above the caller's clearance refused, checked **before** the duplicate check | `assertWithinOwnClearance` |
| type immutable on update | `MarkingDefinitionService#update` |

# 🎯 What counts as a duplicate

Two marking definitions are duplicates when they have:

* the **same tenant** — two tenants may use the same type and order;
* the **same type**, compared **case-insensitively** (`LOWER(type)`, as the existing unique index does; new rows
  are upper case anyway);
* the **same order**.

The definition, the color and the STIX id play no part.

# 🛠️ The fix

## 1. Service — `MarkingDefinitionService`

* New repository query `existsByTypeAndOrderAndTenantIdExcludingId(type, order, tenantId, ignoredId)`, the
  same JPQL shape as `existsByTypeAndDefinitionAndTenantIdExcludingId` (`lower(type)`, `tenant.id`, excluded id).
* New private `validateUniqueOrderOrThrow(type, order, tenantId, ignoredId)`, called:
  * in `create`, right after the clearance check and next to `validateUniqueOrThrow`;
  * in `update`, **only when the order changes**. An admin can still recolor or rename one of two duplicates
    that existed before the fix, and can move one of them to a free order to clean them up.
* Stays after the clearance check, as the duplicate-name check does: an order the caller is cleared for only
  collides with definitions they can already see (clearance covers every order up to the highest held), so the
  400 reveals nothing.

## 2. CSV import — `MarkingImportBatch`

* Keep a `(type, order)` index of the tenant's markings and of the rows already created by the file.
* A row whose `(type, order)` is taken (and whose `(type, definition)` is new) is **skipped** with the existing
  reason `CONFLICT`, with a new param `known_definition` (the definition holding that order) and `earlier_row`
  when the clash is with an earlier row of the file.
* A row with the same `(type, definition)` as an existing marking keeps today's handling (`IGNORED` or
  `CONFLICT` on color/order).

## 3. STIX import — `MarkingDefinitionStixService#importOne`

* Check `(type, order)` before calling `create` and report `Outcome.CONFLICT`. Without that check the
  `BadRequestException` thrown by `create` would abort the whole bundle.

## 4. Database — Flyway migration `V6_<timestamp>__Unique_marking_definition_order_per_type.java`

* Replace the non-unique `idx_marking_definitions_type_order_tenant` by a unique
  `idx_marking_definitions_type_order_tenant_uq ON marking_definitions (LOWER(marking_definition_type),
  marking_definition_order, tenant_id)`: composite with `tenant_id`, as the multi-tenancy rules require. It
  closes the race between two concurrent creations, and it still serves the clearance lookups by type and order.
* The table holds a handful of rows per tenant: a plain `CREATE UNIQUE INDEX` in the migration is enough.
* **Markings that already share a type and order** (made before this fix, e.g. on staging): the migration
  cannot make the index unique while they exist, and it must not change their order on its own (an order
  decides who sees what). So the migration creates the unique index when there are none, and otherwise logs
  them and leaves the old index; an admin then gives one of them another order.

## 5. API error

* `400 Bad Request` with `"A marking definition with the same type and order already exists"`, from
  `BadRequestException`, the same shape as the existing duplicate-name error.
* A race that reaches the unique index gets the generic `409` of `RestBehavior#handleIntegrityException`.

## 6. Frontend

* No form change: the create and update calls already show the server message as an error toast, as for the
  duplicate name. Add the new message to `en.json` and the other language files.
* CSV import report (`marking-definition-import-reasons.ts`): the `CONFLICT` sentence gains a case for
  `known_definition`: *"The order {order} of this type is already held by {known}."* (or *"…by {known}, row {row}
  of the file."*).
* STIX import report: nothing new, `CONFLICT` is already shown.

## 7. Docs

`docs/` does not describe marking definitions yet: no doc change.

# 🧪 Tests

| Level | Test |
|---|---|
| API (`MarkingDefinitionApiTest`) | create with an existing type and order → 400; same order, other type → 201; same type and order in another tenant → 201; type in another case (`tlp`) → 400; update to a taken order → 400 |
| CSV import (`MarkingImportBatchTest`) | row clashing with an existing order → `SKIPPED/CONFLICT` with `known_definition`; two rows of the file with the same order → second one `CONFLICT` with `earlier_row`; same order in another type → created |
| Service (`MarkingDefinitionStixServiceTest`) | bundle with a taken order → that line `CONFLICT`, the others `CREATED` |
| Migration (`UniqueMarkingDefinitionOrderPerTypeMigrationTest`) | no duplicates → unique index present; duplicates → index absent, rows untouched |
| Front (vitest) | import report sentence for `known_definition` |

# 📌 Side effect

Two markings cannot swap orders in one edit any more: move one to a free order first.
