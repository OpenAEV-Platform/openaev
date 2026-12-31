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
allowed it.

**Behind the `MARKING` preview feature**, like the rest of markings. The flag is checked at the entrypoints, not
in `MarkingDefinitionService`: the create, update, delete, STIX import, CSV import and CSV export endpoints answer
`404` while it is off (as the CSV import already did), so the root user and `BYPASS` holders, who pass every
capability check, cannot reach the new rule either. The asset CSV import checks it too.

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
* New private `isOrderTaken(type, order, tenantId, ignoredId)`. Its callers hold the order lock of the type
  (section 4).
* New private `validateUniqueOrderOrThrow(type, order, tenantId, ignoredId)`, called:
  * in `create`, right after the clearance check and next to `validateUniqueOrThrow`;
  * in `update`, **only when the order changes**. An admin can still recolor or rename one of two duplicates
    that existed before the fix, and can move one of them to a free order to clean them up.
* Stays after the clearance check, as the duplicate-name check does: an order the caller is cleared for only
  collides with definitions they can already see (clearance covers every order up to the highest held), so the
  400 reveals nothing.

## 2. CSV import — `MarkingImportBatch`

* The asset CSV import creates markings through the same batch, so it applies the rule too.
* Keep a `(type, order)` index of the tenant's markings and of the rows already created by the file.
* A row whose `(type, order)` is taken (and whose `(type, definition)` is new) is **skipped** with the existing
  reason `CONFLICT`, with a new param `known_definition` (the definition holding that order) and `earlier_row`
  when the clash is with an earlier row of the file.
* A row with the same `(type, definition)` as an existing marking keeps today's handling (`IGNORED` or
  `CONFLICT` on color/order).

## 3. STIX import — `MarkingDefinitionStixService#importOne`

* Check `(type, order)` before calling `create` and report `Outcome.CONFLICT`. Without that check the
  `BadRequestException` thrown by `create` would abort the whole bundle.
* Through `MarkingDefinitionService#isOrderTakenWithinClearance`, which runs the clearance check of `create`
  first: above the caller's clearance it reports nothing and `create` refuses, so the import never tells whether
  a hidden definition holds the order.

## 4. Concurrency and database

No migration: a unique index would apply with the flag off too, so the rule lives in the service only. Markings
that already share a type and order stay as they are; an admin gives one of them another order (an update that
keeps the order is still accepted).

Without an index, two transactions could both find an order free and both write it. Every check-then-write of an order takes a PostgreSQL transaction-scoped advisory lock keyed on the tenant
and the type (`pg_advisory_xact_lock`, `MarkingDefinitionRepository#lockTypeOrders`, the pattern of
`DomainRepository` and `EndpointRepository`). The lock is held until the transaction commits, so the second
transaction waits, then sees the first one's definition and is refused.

Each path takes the lock **before its first read**, so clearance and the order are checked on the state after
the wait, never on one read before it:

| Path | Lock taken |
|---|---|
| create | the type, before `typeExists` and the clearance check |
| update (every update, not only an order change) | the type, then the definition is re-read (`EntityManager#refresh`) before the clearance check and `orderChanged`. Hibernate writes the order column on every update: without this, a recolor loaded before a concurrent order move would write the old order back. An edit that keeps the current order of an existing duplicate is still accepted |
| CSV import and its preview (markings and assets) | every type of the file, before the batch reads the tenant's markings. The asset CSV import previews then imports in one transaction: the lock taken by the preview keeps both reads after any concurrent write |
| STIX import | every type of the bundle, up front, and the type again (reentrant) before the clearance check of each object |

Several types are locked once each, in ascending key order, so two writers cannot deadlock. A hash collision
only makes two unrelated writes wait for each other.

## 5. API error

* `400 Bad Request` with `"A marking definition with the same type and order already exists"`, from
  `BadRequestException`, the same shape as the existing duplicate-name error.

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
| Service (`MarkingDefinitionServiceTest`) | taken order → 400, nothing saved; clearance checked before the lookup; CSV import locks each type once, in key order |
| API (`MarkingDefinitionApiTest`, flag on) | create with an existing type and order → 400; same order, other type → 201; same type and order in another tenant → 201; type in another case (`tlp`) → 400; update to a taken order → 400 |
| API (`MarkingDefinitionApiTest`, flag off) | a `BYPASS` caller's create and STIX import → 404 (its update and delete already answer 404: it is cleared for no marking with the flag off) |
| CSV import (`MarkingImportBatchTest`) | row clashing with an existing order → `SKIPPED/CONFLICT` with `known_definition`; two rows of the file with the same order → second one `CONFLICT` with `earlier_row`; same order in another type → created |
| Service (`MarkingDefinitionStixServiceTest`) | bundle with a taken order → that line `CONFLICT`, the others `CREATED`; every type locked up front |
| Service (`MarkingDefinitionServiceTest`) | order above the caller's clearance → not reported, not looked up; CSV import and preview lock each type once, in key order, before reading; create locks before reading the type; update locks and re-reads before the clearance check |
| Concurrency (`MarkingDefinitionOrderConcurrencyIntegrationTest`, real database) | two transactions creating one order: the second waits on the lock, then is refused, one row; an order moved while a file is previewed then imported in one transaction (the asset CSV import) → the row at the new order is `CONFLICT`; a recolor loaded before an order move → refused, the old order is not written back |
| Front (vitest) | import report sentence for `known_definition` |

# 📌 Side effect

Two markings cannot swap orders in one edit any more: move one to a free order first.
