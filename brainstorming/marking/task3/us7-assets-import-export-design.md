# Design — Export and import endpoints with their markings (#8776)

Issue: [OpenAEV-Platform/openaev#8776](https://github.com/OpenAEV-Platform/openaev/issues/8776), Task.3 US.7, parent #8029. Feature flag `MARKING`.
After approval this design is saved to `brainstorming/marking/task3/us7-assets-import-export-design.md` (next to the other marking designs), then turned into an implementation plan.

## 1. Context and intent

Assets carry markings (`Asset.markingIds`, `text[]`), which restrict who can read them. The endpoint CSV export/import exists but ignores markings. The main use case is **moving endpoints from one tenant or instance to another**, where markings are often missing or differ on the target.

**The model is the marking-definitions import (Task 1 US7, #8690), reused as much as possible.** The import is one step. Everything valid is written. Every endpoint that cannot be imported with its markings is listed in a report, with a download of those rows. The user fixes the file on their side and re-imports it. Nothing existing is overwritten, and the user makes no choices in the UI.

Principle carried from Task 3/4: an unmarked asset is visible to everyone, so **an endpoint is never imported without the markings the file gives it**. It is imported with all of them, or not at all.

## 2. Goals, non-goals, anti-goals

**Goals:**
- AC1: export carries each endpoint's markings.
- AC2: imported endpoints are linked to their markings.
- AC3: a missing marking is created.
- AC4: same type + definition + colour + order is reused, never duplicated.
- AC5: an endpoint whose marking differs from the target's (order or colour) is not imported. It is reported and downloadable.

**Deviation from the issue text, to update on the issue/with the PO:**
- AC3 drops "after the user approves it in a pop-up". Created markings are reported after the import instead.
- AC5's "warning" becomes "not imported, reported, downloadable".
- This answers the issue's "To be defined" item (how an order conflict is resolved): the user fixes the file and re-imports.

**Non-goals:** de-duplicating endpoints (every row still creates a new endpoint, as today), security platforms (they have no CSV import), the OpenCTI/STIX format, asset groups (they carry no markings), a preview or confirm step, per-conflict choices.

**Anti-goals:**
- An import that lets a user assign or create markings they could not assign or create by hand.
- An endpoint imported without one of its markings.
- Overwriting an existing marking definition.
- A second copy of the marking conflict rules.

## 3. Current state (verified)

- **Export:** `MapperService.getEndpointsToExport` (branch `issue/8776`, commit `47db49ea01`, not pushed) writes column 13 `asset_marking_definitions`. It holds a JSON set of `MarkingDefinitionExportImport` (`marking_definition_type/definition/color/order`), built from `listAssignable(ctx)`.
- **Import:** `MapperApi#importEndpoints` (legacy `io.openaev.rest`) calls `MapperService.importEndpointsCsv`. It reads columns by position, is all-or-nothing, returns `void`, and doesn't map column 13. The marking block is commented out, and it bypasses `AssetMarkingsService`.
- **Asset marking write:** `AssetMarkingsService.markAsset(tenantId, asset, ids)` checks clearance and the `MANAGE_MARKING_ASSIGNMENT` capability.
- **Marking import to reuse (backend):**
  - `MarkingRow(position, type, definition, color, order)`.
  - `MarkingImportBatch` is pure. Per row it returns `CREATED`, `IGNORED` (identical), `SKIPPED`·`CONFLICT` (same type + definition with another colour and/or order, against the tenant or an earlier row; params `order/known_order`, `color/known_color`, `earlier_row`), `SKIPPED`·`INSUFFICIENT_ACCESS`, or `SKIPPED`·`MISSING_FIELD/VALUE_TOO_LONG/INVALID_VALUE`.
  - `MarkingDefinitionService.importAll(tenantId, userId, rows)` runs the batch, then `saveCreated` (auto-grant groups, cache eviction).
  - Shared report: `RowImportResult` → `ImportReportMapper.toReport` → `ImportReport`.
- **Marking import to reuse (front):**
  - `components/common/import/ImportReportDialog.tsx`: counts, skipped rows with reason chip and sentence, and **"Download skipped rows"**. The download builds a CSV from `import_columns` and `import_row_values`. Its alert already says "Fix them in your file and import it again".
  - `marking-definition-import-reasons.ts` holds the labels and sentences, including the conflict sentences.
  - `MarkingDefinitionImport.tsx` shows the wiring.

## 4. Approaches

| | Approach | Trade-off |
|---|---|---|
| **Chosen** | **One-step import with a report, the marking import's model.** The markings found in the endpoint file go through `MarkingImportBatch`. Endpoints carrying a refused marking are skipped and reported, and the existing `ImportReportDialog` shows them with their download | Maximal reuse, with no new UI component and no change to the batch or the dialog. Markings are created without prior approval (AC3 reworded) |
| Rejected | Preview + confirm with per-conflict choices (the earlier version of this design) | Two calls, a decisions payload, 409 handling and dialog extensions. The user prefers report-and-reimport |
| Rejected | Preview + confirm without choices | Keeps AC3's approval but doubles the calls for little gain, once conflicts are no longer resolved in the UI |

## 5. Behaviour and build

### 5.1 Export
- Each endpoint row carries all its markings in `asset_marking_definitions` (JSON array of type, definition, colour, order). The exporter only sees assets whose markings they all hold, so nothing is hidden.
- CSV injection is neutralised (`CsvInjectionUtils.neutralise`, as in `MarkingDefinitionMapper.toCsvExport`).
- With `MARKING` off, the export has no `asset_marking_definitions` column at all (user's decision), so the file is the 13-column format of before.

### 5.2 Import: one call `POST .../import/csv` → `ImportReport`
In one transaction:

1. **Read** the endpoint file (existing columns + column 13).
2. **Extract markings.** Parse each JSON cell. Build **one `MarkingRow` per distinct (type, definition, colour, order)**, normalised with `MarkingDefinitionNormalizer`, with the CSV-injection prefix unescaped as `MarkingCsvParser` does. `position` = the data row of the first endpoint carrying it. Keep a map from marking to the endpoint rows that carry it.
3. **Classify** the marking rows with the batch, without saving. This means a new `MarkingDefinitionService.previewAll(tenantId, userId, rows)`, which is `importAll` without `saveCreated`, sharing one private method. It is the only change to the marking service. Then apply the asset-specific checks, using existing reasons only:
   - `CREATED` when the caller lacks *manage marking definitions* → `INSUFFICIENT_ACCESS`.
   - A marking the caller could not **assign** → `INSUFFICIENT_ACCESS`. That covers one above their clearance (existing or to be created) and a new type none of their groups would hold after the auto-grant. Otherwise the importer locks themself out.
   - The caller lacks `MANAGE_MARKING_ASSIGNMENT` → every marking `INSUFFICIENT_ACCESS`. Marked endpoints are skipped; unmarked ones import.
4. **Decide each endpoint.** An endpoint is skipped if any of its markings is not `CREATED`/`IGNORED` (conflict on order **or** colour, insufficient access, invalid marking value), or if its marking cell is not valid JSON (`INVALID_VALUE`, `column = asset_marking_definitions`). Bad category/subcategory → skipped with `INVALID_VALUE` on its column *(my call: the report now exists, and the download lets the user fix it with the rest; today the whole file fails)*.
5. **Create markings** by calling `importAll` with **only the marking rows used by surviving endpoints**, so an unused marking is never created. The batch runs twice on small inputs, which is fine.
6. **Create endpoints** (existing `importEndpointsCsv` logic, tags included) and mark each through `AssetMarkingsService`. Ids are resolved by key: identical markings map to the existing id, created ones to the new id.
7. **Report.** The rows are the **endpoints**. `import_columns` = the endpoint CSV columns in file order (`asset_name` … `asset_marking_definitions`). `import_row_values` = the values as read, including the raw marking cell. So **"Download skipped rows" gives a file that re-imports as is** once fixed. A skipped endpoint's reason is the batch reason of its first refused marking. Params: the batch params plus `marking_type`/`marking_definition`, so the sentence names the marking ("TLP:AMBER: order 2 in the file, 3 on this platform"). Created markings are listed in the response so the dialog can say which markings were created (AC3 without the pop-up) *(builder: a generic optional field or a wrapper DTO)*.

A file that disagrees with itself (`TLP:AMBER` order 2 on one row, 3 on another): the batch reports the second as `CONFLICT` with `earlier_row`, so the endpoints carrying the second version are skipped.

### 5.3 Frontend
- `ImportUploaderEndpoints`, when `MARKING` is on, calls the new action, then opens **`ImportReportDialog` unchanged** with:
  - `columnLabels` for the endpoint columns;
  - `downloadFileName="EndpointsSkipped.csv"`;
  - a new `endpoint-import-reasons.ts` that reuses the sentences of `marking-definition-import-reasons.ts`, prefixed with the marking name.
- It refreshes the list when `import_created > 0`. With the flag off, today's flow stays.
- If the dialog must also list created markings, that is one optional generic prop (e.g. a summary slot). Builder.

### 5.4 Placement and guards
- **The existing route is reused (user's decision): `POST /api/mappers/import/csv?csvType=ENDPOINTS`** (legacy `MapperApi#importEndpoints`), rather than a new API in `io.openaev.api`. API clients keep one import route. `MapperApi` resolves the tenant (`writeScopeResolver.tenantForWrite(ctx, null)`) and calls `EndpointCsvImportService.importCsv` once. With `MARKING` on and `csvType=ENDPOINTS`, the service runs the import above and the route returns the report. With `MARKING` off, the same service imports the file with the same reader and the same row check, all-or-nothing: the first refused row, or a filled marking column, fails the file with a 400 before any write, and the response stays empty. The legacy `MapperService.importMappersCsv` is removed (review: one reader and one row check for both paths, so removing the flag deletes one branch). Any other `csvType` is refused with a 400.
- Costs accepted: the route stays in the legacy package; its permission stays `@AccessControl(Action.WRITE, ResourceType.MAPPER)` (`MANAGE_TENANT_SETTINGS`, as today); a generic route returns an endpoint-specific report; behind the flag, API clients get a report body instead of an empty one.
- `@Transactional(rollbackFor = Exception.class)`.
- File validation: CSV extension only, **no 1 MB cap** (large migrations must pass; today's endpoint import has none) *(my call)*.
- **A filled marking column on a path that cannot apply it is refused with a 400 and a clear message (user's decision).** This is the import the route runs when `MARKING` is off. An empty or absent column behaves as today. Column 13 is new, so nothing existing breaks.
- An old file without column 13 imports with no markings, as today.

## 6. Left to the builder
- How created markings appear in the response and the dialog.
- How "would hold after auto-grant" is predicted for a new type (`TenantGroupService` auto-new-marking groups and the caller's groups).
- Export cleanup: the `ctx` `TODO`, `findAllByIdInTenant` on the union of ids instead of `listAssignable`, and an ordered list instead of a `HashSet` for a stable file.
- i18n keys in `en.json` (then the DeepL run by a human).

## 7. Calls made without asking (check these while reading)
- Bad category/subcategory rows become skipped rows (with `MARKING` on) instead of failing the file.
- An unused marking is never created.
- A caller without `MANAGE_MARKING_ASSIGNMENT`: marked endpoints are skipped, unmarked ones import.
- A skipped endpoint shows the reason of its first refused marking, naming the marking.
- No 1 MB cap.
- Created markings are listed in the report.

## 8. Verification
- **Unit:**
  - extraction (JSON cell → distinct `MarkingRow`s, positions, unescaping);
  - the asset checks (capability, cannot-assign, no assignment capability);
  - endpoint skip rules (order conflict, colour conflict, in-file clash, malformed cell, bad category);
  - `previewAll` writes nothing;
  - the skipped-rows values re-import as is.
  - Use `given_X_should_Y` names, `@Nested`, `MarkingDefinitionFixture`/`Composer`.
- **Integration (new `EndpointImportMarkingsApiTest`, on the mapper route):**
  - export from tenant A, import into tenant B;
  - missing marking created;
  - identical marking reused (no duplicate);
  - order conflict and colour conflict skipped;
  - creation without the capability;
  - above-clearance refusal;
  - no `MANAGE_MARKING_ASSIGNMENT`;
  - an old 13-column file;
  - a marked file refused with the flag off;
  - download → fix → re-import round trip;
  - a tenant isolation test (add-test skill).
- **Existing tests stay green:** `MarkingDefinitionServiceTest` Import*, `MarkingDefinitionApiTest` ExportAndImport*, `ImportExportMapperApiTest`, front tests of `ImportReportDialog` and the marking import.
- **Commands:** `mvn spotless:apply`, targeted `mvn test`, `yarn lint && yarn check-ts`, `yarn generate-types-from-api`.
- **Manual:** export endpoints from tenant A with TLP plus a custom marking. Import into tenant B, where TLP:AMBER has another order and the custom marking is missing. Check that the custom marking is created, the TLP:AMBER endpoints are in the report, and the download fixes and re-imports cleanly. Confirm the marking-definitions import is unchanged.
