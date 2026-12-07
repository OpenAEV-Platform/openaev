# Endpoints export / import with markings — Implementation Plan (#8776)

> **Changed after execution:** the import reuses the existing route `POST /api/mappers/import/csv?csvType=ENDPOINTS` instead of the new `EndpointImporterApi` of Task 6 (see design §5.4). The test is `io.openaev.rest.EndpointImportMarkingsApiTest`.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Export each endpoint with its markings, and import an endpoint CSV in one step. Valid endpoints are created with their markings, missing markings are created, and every endpoint that cannot keep its markings is reported with a re-importable download.

**Architecture:**
- The markings found in the endpoint file become `MarkingRow`s and go through the existing `MarkingImportBatch`: first as a dry run (`previewAll`), then as `importAll` on the markings still needed.
- A pure decider turns the batch result plus the caller's rights into a per-endpoint decision.
- A use-case service (`EndpointCsvImportService`) creates endpoints and marks them through `AssetMarkingsService`, then returns the shared `ImportReport`.
- The front reuses `ImportReportDialog`.

**Tech Stack:** Java 21 / Spring Boot, opencsv, Jackson, JUnit 5 + MockMvc; React / TypeScript, Filigran Design System, vitest.

**Spec:** `brainstorming/marking/task3/us7-assets-import-export-design.md`

## Global Constraints

- Feature flag `MARKING` (`PreviewFeature.MARKING`; front `isFeatureEnabled('MARKING')`).
- New API code goes in `io.openaev.api.*` only. No new controller, DTO or mapper in `io.openaev.rest`.
- The API calls **one** service method. The import orchestration lives in a use-case service named after the use case, not in an aggregate service.
- No change to `MarkingImportBatch` and no change to the existing behaviour of `ImportReportDialog`. New dialog props are optional.
- An endpoint is imported with **all** its markings or not at all. An existing marking definition is never overwritten.
- A marking whose type + definition exists with another **order or colour** is a conflict: the endpoints carrying it are skipped.
- A marking that only skipped endpoints use is never created.
- A filled `asset_marking_definitions` column is refused with a 400 on the legacy `MapperApi#importEndpoints` route, and on the new route when `MARKING` is off.
- No 1 MB cap on the new route.
- Report rows are endpoints. `import_columns` are the endpoint CSV columns in file order, and `import_row_values` are the cells as read, so the "Download skipped rows" file re-imports as is.
- Existing reasons only: `INVALID_VALUE`, `CONFLICT`, `INSUFFICIENT_ACCESS` (plus the batch's `MISSING_FIELD`, `VALUE_TOO_LONG`).
- Tests: `@Nested` + `@DisplayName`, `given_X_should_Y`, AAA comments, OpenAEV `@WithMockUser`, `MarkingDefinitionFixture` / `MarkingDefinitionComposer`.
- After editing Java: `./scripts/hooks/format-java.sh`. Commits follow Conventional Commits, signed, `(#8776)` suffix.

## Review Focus

1. **A marking cell exported with CSV-injection neutralisation** (`'=EVIL`) must import back as `=EVIL`, not `'=EVIL`. That is what a re-import of an export expects. → Task 3 test `given_neutralisedType_should_undoNeutralisation`.
2. **The same marking written in another case or with spaces** (`tlp ` / `TLP`) in two rows must count as one marking, not as an in-file conflict. → Task 3 test `given_sameMarkingDifferentCase_should_yieldOneRow`.
3. **An endpoint with an empty cell, `[]`, or a 13-column row** (old file) imports with no markings. → Task 3 test `given_emptyOrMissingCell_should_haveNoMarkings`; Task 6 test `given_oldThirteenColumnFile_should_importWithoutMarkings`.
4. **A marking created for a new type while the caller is in no auto-new-marking group** must not be created, and its endpoints must be skipped. Otherwise the importer could no longer see what they imported. → Task 2 test `given_newTypeAndNoAutoNewMarkingGroup_should_notCover`; Task 6 test `given_newTypeCallerWouldNotHold_should_skipAndNotCreate`.
5. **The downloaded skipped rows, once fixed, re-import cleanly** (columns, order, raw marking cell). → Task 6 test `given_skippedRowsFixed_should_reimport`.

---

### Task 1: Export markings in the endpoint CSV

Finishes the export started in `47db49ea01`.

**Files:**
- Modify: `openaev-api/src/main/java/io/openaev/service/MapperService.java` (`exportMappersCsv`, `getEndpointsToExport`, `getEndpointMarkings`)
- Modify: `openaev-api/src/main/java/io/openaev/rest/asset/endpoint/form/EndpointExportImport.java` (column 13 already added: keep)
- Test: `openaev-api/src/test/java/io/openaev/rest/ImportExportMapperApiTest.java`

**Interfaces:**
- Produces: column `asset_marking_definitions` (position 13) = JSON array of `MarkingDefinitionImportExport` (`marking_definition_type`, `marking_definition_definition`, `marking_definition_color`, `marking_definition_order`), sorted by type, then order. Empty string when the endpoint has no marking or `MARKING` is off.

- [ ] **Step 1: Write the failing tests** in a new `@Nested @DisplayName("Export with markings") class ExportWithMarkings`:
  - `given_endpointWithTwoMarkings_should_exportBothInCell`: parse column 13 of the exported line with Jackson. Assert 2 elements, ordered by type, with the fixture's type, definition, colour and order.
  - `given_endpointWithoutMarking_should_exportEmptyCell`: column 13 is `""`.
  - `given_markingFlagOff_should_exportEmptyCell`.
- [ ] **Step 2:** Run `mvn test -pl openaev-api -Dtest=ImportExportMapperApiTest` and expect FAIL (cell is a `HashSet` JSON, or the column is missing).
- [ ] **Step 3: Implement.**
  - Build a `Map<String, MarkingDefinition>` by id from `listAssignable(ctx)` once.
  - Map each endpoint's `markingIds` through it to a `List` sorted by type, then order.
  - Write `""` when that list is empty or the flag is off (`PreviewFeatureService`).
  - Replace the `@param ctx TODO` javadoc with what `ctx` scopes.
- [ ] **Step 4:** Run the same command and expect PASS.
- [ ] **Step 5: Commit** `feat(marking): export endpoint markings in the endpoint csv (#8776)`.

### Task 2: Marking-side reuse hooks

**Files:**
- Modify: `openaev-api/src/main/java/io/openaev/service/marking_definition/MarkingDefinitionService.java`
- Modify: `openaev-api/src/main/java/io/openaev/service/marking_definition/MarkingDefinitionNormalizer.java` (class and `normalize` become `public`)
- Create: `openaev-api/src/main/java/io/openaev/service/marking_definition/AssignableMarkings.java`
- Modify: `openaev-api/src/main/java/io/openaev/service/TenantGroupService.java` (+ the group repository's derived `exists…` query)
- Modify: `openaev-api/src/main/java/io/openaev/api/asset/AssetMarkingsService.java`
- Test: `openaev-api/src/test/java/io/openaev/service/marking_definition/MarkingDefinitionServiceTest.java`, `openaev-api/src/test/java/io/openaev/api/asset/AssetMarkingsApiTest.java` (or its service test)

**Interfaces (produced):**
- `public RowImportResult previewAll(String tenantId, String userId, List<MarkingRow> rows)`, `@Transactional(readOnly = true)`. Same batch as `importAll`, never saves. `importAll` and `previewAll` share one private `runBatch(...)` returning `MarkingImportBatch.Outcome`.
- `public List<MarkingDefinition> findAllInTenant(String tenantId)`, read-only: the tenant's markings, used to resolve ids by key after creation.
- `public AssignableMarkings assignableMarkings(String tenantId, String userId)`.
- `public final class AssignableMarkings` with a package-private constructor `(Clearance clearance, Set<String> existingTypes, boolean receivesNewMarkings)` and `public boolean covers(String type, int order)`:
  - true when `clearance.allows(type, order)`;
  - or when `type` (normalised) is not in `existingTypes` and `receivesNewMarkings`.
  - The first admin is covered by `Clearance.everyLevel()`.
- `TenantGroupService.receivesNewMarkings(String tenantId, String userId): boolean`: the user belongs to a group of the tenant with `autoNewMarking = true`.
- `AssetMarkingsService.hasMarkingAssignmentCapability(String tenantId, User user): boolean`. It extracts the body of the private `assertMarkingAssignmentCapability`, which now calls it.
- `MarkingDefinitionNormalizer.normalize(String)` becomes public.

- [ ] **Step 1: Write the failing tests.** In `MarkingDefinitionServiceTest`, a `@Nested @DisplayName("Preview") class Preview`:
  - `given_newMarking_should_reportCreatedAndSaveNothing`: the report row is `CREATED`, and the repository count is unchanged.
  - `given_sameKeyOtherOrder_should_reportConflictAndSaveNothing`.

  And `@Nested @DisplayName("Assignable markings") class Assignable`:
  - `given_existingTypeWithinClearance_should_cover`;
  - `given_existingTypeAboveClearance_should_notCover`;
  - `given_newTypeAndAutoNewMarkingGroup_should_cover`;
  - `given_newTypeAndNoAutoNewMarkingGroup_should_notCover`.

  In the asset markings test: `given_noAssignmentCapability_should_returnFalse` and `given_assignmentCapability_should_returnTrue`.
- [ ] **Step 2:** Run `mvn test -pl openaev-api -Dtest='MarkingDefinitionServiceTest,AssetMarkingsApiTest'` and expect FAIL (methods missing).
- [ ] **Step 3: Implement** the interfaces above. `existingTypes` = normalised types of `repository.findAllByTenantId(tenantId)`.
- [ ] **Step 4:** Run the same command and expect PASS, including the existing `Import*` nested tests.
- [ ] **Step 5: Commit** `feat(marking): expose marking import preview and assignability for asset imports (#8776)`.

### Task 3: Extract marking rows from the endpoint file

**Files:**
- Create: `openaev-api/src/main/java/io/openaev/service/endpoint_import/EndpointMarkingCells.java`
- Test: `openaev-api/src/test/java/io/openaev/service/endpoint_import/EndpointMarkingCellsTest.java` (plain unit test)

**Interfaces:**
- Consumes: `MarkingRow(int position, String type, String definition, String color, String order)`, `MarkingDefinitionNormalizer.normalize`, `CsvInjectionUtils.undoNeutralisation`, the `MarkingDefinitionImportExport` JSON names.
- Produces:
  - `static ExtractedMarkings extract(List<String> cells, ObjectMapper mapper)`. `cells.get(i)` is the marking cell of data row `i + 1`, and `null` when the row has no column 13.
  - `record ExtractedMarkings(List<MarkingRow> rows, Map<Integer, List<Integer>> rowIndexesByEndpoint, Set<Integer> invalidEndpoints)`, where:
    - `rows`: one per distinct (normalised type, normalised definition, lower-cased colour, trimmed order), in first-seen order. `position` = the data row of the first endpoint carrying it. Type and definition are passed **un-normalised but un-neutralised**, because the batch normalises them.
    - `rowIndexesByEndpoint`: endpoint position → indexes into `rows`, in the cell's order. Absent means no marking.
    - `invalidEndpoints`: positions whose cell is not a JSON array of objects.

- [ ] **Step 1: Write the failing tests:**
  - `given_twoEndpointsSameMarking_should_yieldOneRowAtFirstPosition`;
  - `given_sameMarkingDifferentCase_should_yieldOneRow`;
  - `given_sameKeyDifferentOrder_should_yieldTwoRows` (the batch flags the second as an in-file conflict);
  - `given_neutralisedType_should_undoNeutralisation` (`"'=EVIL"` → `"=EVIL"`);
  - `given_emptyOrMissingCell_should_haveNoMarkings` (`""`, `"[]"`, `null`);
  - `given_malformedJson_should_markEndpointInvalid`.
- [ ] **Step 2:** Run `mvn test -pl openaev-api -Dtest=EndpointMarkingCellsTest` and expect FAIL.
- [ ] **Step 3: Implement** `extract` (pure, static, no Spring).
- [ ] **Step 4:** Run the same command and expect PASS.
- [ ] **Step 5: Commit** `feat(marking): read the markings of an endpoint csv as marking rows (#8776)`.

### Task 4: Decide each endpoint

**Files:**
- Create: `openaev-api/src/main/java/io/openaev/service/endpoint_import/EndpointImportDecider.java`
- Test: `openaev-api/src/test/java/io/openaev/service/endpoint_import/EndpointImportDeciderTest.java` (plain unit test)

**Interfaces:**
- Consumes: `ExtractedMarkings` (Task 3), `RowImportResult` from `previewAll` (rows aligned by index with `ExtractedMarkings.rows`), `AssignableMarkings` (Task 2).
- Produces:
  - `record ImportRights(boolean canCreateDefinitions, boolean canAssignMarkings, AssignableMarkings assignable)`.
  - `record EndpointDecision(int position, ImportRowReason reason, Map<String, String> params)`. `reason == null` means import.
  - `record Decisions(List<EndpointDecision> endpoints, Set<Integer> markingIndexesToCreate)`.
  - `static Decisions decide(int endpointCount, ExtractedMarkings markings, RowImportResult preview, ImportRights rights)`.
- Rules, per marking index, first match wins:
  1. Batch row `SKIPPED` → its reason and params.
  2. `!canAssignMarkings` → `INSUFFICIENT_ACCESS`, param `missing_capability=MANAGE_MARKING_ASSIGNMENT`.
  3. `CREATED && !canCreateDefinitions` → `INSUFFICIENT_ACCESS`, param `missing_capability=MANAGE_MARKING_DEFINITION`.
  4. `!assignable.covers(type, order)` → `INSUFFICIENT_ACCESS`, param `cannot_assign=true`.
  5. Otherwise OK.
- An endpoint in `invalidEndpoints` → `INVALID_VALUE`, `column=asset_marking_definitions`.
- An endpoint is skipped with the result of its **first** refused marking. Its params gain `marking_type` and `marking_definition` (normalised).
- `markingIndexesToCreate` = indexes whose batch status is `CREATED` and that at least one **imported** endpoint uses.

- [ ] **Step 1: Write the failing tests:**
  - `given_identicalMarking_should_import`;
  - `given_orderConflict_should_skipWithConflictAndMarkingName`: the params hold `order`, `known_order`, `marking_type` and `marking_definition`;
  - `given_colorOnlyConflict_should_skip`;
  - `given_createdWithoutDefinitionCapability_should_skipAndNotCreate`;
  - `given_noAssignmentCapability_should_skipMarkedAndImportUnmarked`;
  - `given_notCovered_should_skip`;
  - `given_markingUsedOnlyBySkippedEndpoint_should_notBeCreated`: endpoint A carries NEW + CONFLICT, so NEW is not in `markingIndexesToCreate`;
  - `given_invalidCell_should_skipWithInvalidValue`.
- [ ] **Step 2:** Run `mvn test -pl openaev-api -Dtest=EndpointImportDeciderTest` and expect FAIL.
- [ ] **Step 3: Implement** `decide` (pure, static).
- [ ] **Step 4:** Run the same command and expect PASS.
- [ ] **Step 5: Commit** `feat(marking): decide which endpoints keep their markings on import (#8776)`.

### Task 5: Refuse marked files where markings cannot be applied (legacy route)

**Files:**
- Modify: `openaev-api/src/main/java/io/openaev/service/MapperService.java` (`setEndpointsColumnMapping` gains `"markingDefinitions"`; `importEndpointsCsv`; the catch message in `importMappersCsv`)
- Test: `openaev-api/src/test/java/io/openaev/rest/ImportExportMapperApiTest.java`, plus `src/test/resources/csv-test-files/EndpointsWithMarkings.csv` (14 columns, one non-empty marking cell)

**Interfaces:**
- Produces: `public Endpoint buildEndpoint(TxCtx ctx, EndpointExportImport row)` in `MapperService`. This is the existing per-row body (fields, IPs, MACs, tag upsert, category, URL, internet facing) extracted, and is reused by Task 6. The commented-out marking block is deleted.
- Produces: `static ColumnPositionMappingStrategy<EndpointExportImport> setEndpointsColumnMapping()` becomes package-visible or public for Task 6.

- [ ] **Step 1: Write the failing tests:**
  - `given_fileWithMarkings_should_refuseOnLegacyRoute`: 400, and the message names the marking-aware import; no endpoint created.
  - `given_existingEndpointsCsv_should_stillImport`: the existing `Endpoints.csv` is unchanged.
- [ ] **Step 2:** Run `mvn test -pl openaev-api -Dtest=ImportExportMapperApiTest` and expect FAIL.
- [ ] **Step 3: Implement.**
  - Before any write, if any row has a non-blank `markingDefinitions`, throw `BadRequestException("This file carries markings: import it from the endpoints list with markings enabled")`.
  - Extract `buildEndpoint`.
  - Fix "Error during export CSV" → "Error during import CSV".
- [ ] **Step 4:** Run the same command and expect PASS.
- [ ] **Step 5: Commit** `fix(marking): refuse endpoint files with markings on the legacy import (#8776)`.

### Task 6: Endpoint import service and API

**Files:**
- Create: `openaev-api/src/main/java/io/openaev/service/endpoint_import/EndpointCsvImportService.java`
- Create: `openaev-api/src/main/java/io/openaev/service/endpoint_import/EndpointImportResult.java`
- Create: `openaev-api/src/main/java/io/openaev/api/asset/endpoint/EndpointImporterApi.java`
- Create: `openaev-api/src/main/java/io/openaev/api/asset/endpoint/dto/EndpointImportReport.java`
- Create: `openaev-api/src/main/java/io/openaev/api/asset/endpoint/EndpointImportReportMapper.java`
- Modify (if the arch test asks): `TenantScopedEntrypointsTxCtxArchTest` registration
- Test: `openaev-api/src/test/java/io/openaev/api/asset/endpoint/EndpointImporterApiTest.java`

**Interfaces:**
- Consumes: Tasks 2–5. Also `EndpointService.createEndpoint(Endpoint, String tenantId)`, `AssetMarkingsService.markAsset(String tenantId, Asset, Set<String>)`, `AssetCategorizationValidator.validate`, `ImportResultRow`, `RowImportResult.of`, `ImportReportMapper.toReport`, `PermissionService.holdsInTenant` + `hasCapabilityPermission(caller, ResourceType.MARKING_DEFINITION, Action.WRITE)`.
- Produces:
  - `record EndpointImportResult(RowImportResult endpoints, List<ImportResultRow> createdMarkings)`. `createdMarkings` = the `CREATED` rows of `importAll`.
  - `EndpointCsvImportService.importCsv(TxCtx ctx, String tenantId, User caller, MultipartFile file): EndpointImportResult`, `@Transactional(rollbackFor = Exception.class)`.
  - `record EndpointImportReport(@JsonProperty("endpoint_import_report") ImportReport report, @JsonProperty("endpoint_import_created_markings") List<Map<String, String>> createdMarkings)`. Each map holds the created marking's `type`, `definition`, `color` and `order` values.
  - `POST {EndpointApi.TENANT_ENDPOINT_URI}/import/csv`, multipart `file` → `EndpointImportReport`. Annotations: `@LogExecutionTime`, `@AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.ASSET)` (the same resource type as endpoint create), `@Operation`. Tenant from `writeScopeResolver.tenantForWrite(ctx, null)`. The file check is in the service: the extension must be `csv` (`UploadedFileUtils` extension check), with no size cap beyond Spring's multipart limit.
- `importCsv` recipe (named private steps):
  1. `readRows`: read the bytes once. Raw `String[]` lines via `CSVReader` (`DEFAULT_SEPARATOR`, header skipped) give the values map, column name → raw cell, names = the 14 `@CsvBindByName` columns in position order. Beans via `CsvToBean` with `setEndpointsColumnMapping()`.
  2. `refuseMarkingsWhenFlagOff`: when `MARKING` is off and any marking cell is non-blank → `BadRequestException` (same message as Task 5).
  3. Category check per row: `AssetCategorizationValidator.validate` failure → that endpoint `INVALID_VALUE`, `column=asset_category`.
  4. `EndpointMarkingCells.extract`, then `markingDefinitionService.previewAll`, then `EndpointImportDecider.decide`. The rights come from `PermissionService` (definition capability), `assetMarkingsService.hasMarkingAssignmentCapability` and `markingDefinitionService.assignableMarkings`.
  5. `markingDefinitionService.importAll(tenantId, userId, rows at markingIndexesToCreate)`.
  6. `idsByKey` from `findAllInTenant(tenantId)`, keyed by normalised type + definition.
  7. For each imported endpoint: `mapperService.buildEndpoint`, then `createEndpoint`, then `markAsset` with its ids.
  8. `RowImportResult.of(columns, rows)`: `CREATED` for imported endpoints, `SKIPPED` + reason + params for the others, values = the raw cells.

- [ ] **Step 1: Write the failing integration tests** (`@WithMockUser` with the asset write, marking definition write and marking assignment capabilities unless stated otherwise; files built in the test from a `MarkingDefinitionComposer` export or inline CSV):
  - `given_exportFromTenantA_should_importIntoTenantBWithMarkings`: the endpoints in B carry B's marking ids.
  - `given_missingMarking_should_createItAndListItInCreatedMarkings`.
  - `given_identicalMarking_should_reuseWithoutDuplicate`: the B marking count is unchanged.
  - `given_orderConflict_should_skipEndpointAndKeepExistingMarking`.
  - `given_colorConflict_should_skipEndpoint`.
  - `given_noDefinitionCapability_should_skipEndpointsNeedingCreation`.
  - `given_noAssignmentCapability_should_importOnlyUnmarkedEndpoints`.
  - `given_markingAboveClearance_should_skip`.
  - `given_newTypeCallerWouldNotHold_should_skipAndNotCreate`.
  - `given_badSubcategory_should_skipOnlyThatRow`.
  - `given_oldThirteenColumnFile_should_importWithoutMarkings`.
  - `given_markingFlagOffAndMarkedFile_should_return400`.
  - `given_skippedRowsFixed_should_reimport`: build a CSV from the report's `import_columns` + `import_row_values` of the skipped rows, fix the order cell, re-import, and expect all `CREATED`.
  - Tenant isolation (see `.claude/skills/add-test/TENANT_ISOLATION.md`): `given_sameMarkingOnlyInTenantA_should_createItInTenantB`.
- [ ] **Step 2:** Run `mvn test -pl openaev-api -Dtest=EndpointImporterApiTest` and expect FAIL (404 route).
- [ ] **Step 3: Implement** the service, the result record, the DTO, the mapper and the API above.
- [ ] **Step 4:** Run the same command and expect PASS. Then run `mvn test -pl openaev-api -Dtest='*ArchTest'` and expect PASS (register the entrypoint if `TenantScopedEntrypointsTxCtxArchTest` asks).
- [ ] **Step 5: Commit** `feat(marking): import endpoints with their markings (#8776)`.

### Task 7: Front: import dialog, reasons, docs

**Files:**
- Modify: `openaev-front/src/actions/assets/endpoint-actions.ts`
- Modify: `openaev-front/src/admin/components/assets/endpoints/ImportUploaderEndpoints.tsx`
- Create: `openaev-front/src/admin/components/assets/endpoints/endpoint-import-reasons.ts`
- Modify: `openaev-front/src/components/common/import/ImportReportDialog.tsx` (optional `summary?: ReactNode`, rendered under the counts)
- Modify: `openaev-front/src/utils/api-types.d.ts` (`yarn generate-types-from-api`), `openaev-front/src/utils/lang/en.json`
- Modify: `docs/docs/usage/build/assets.md` (lines 95–101: the column list gains `asset_marking_definitions`; one paragraph on created markings, skipped endpoints and the download-fix-re-import loop)
- Test: `openaev-front/src/__tests__/components/common/import/ImportReportDialog.test.tsx`, new `openaev-front/src/__tests__/admin/components/assets/endpoints/endpoint-import-reasons.test.ts`

**Interfaces:**
- Consumes: `EndpointImportReport` from `api-types.d.ts`; `ImportFileError`; `marking-definition-import-reasons.ts`.
- Produces:
  - `importEndpointsWithMarkings(file: File): Promise<EndpointImportReport>`, posting to `${ENDPOINT_URI}/import/csv`. Like `importMarkingDefinitions`: a 400 with a message → `ImportFileError`, otherwise `notifyErrorHandler`.
  - `endpointImportReasons(t: Translate): Record<ImportRowReason, MarkingDefinitionImportReason>`: the marking reasons, with each `message` prefixed `"{type}:{definition} — "` when `marking_type` is present. `INSUFFICIENT_ACCESS` adds sentences for `missing_capability` and `cannot_assign`, and `INVALID_VALUE` for `column=asset_marking_definitions` and `asset_category`.

- [ ] **Step 1: Write the failing tests:**
  - `ImportReportDialog`: `renders the summary under the counts when given`; `renders as before without summary`.
  - `endpoint-import-reasons`: `prefixes the marking name on a conflict`; `explains a missing assignment capability`.
- [ ] **Step 2:** Run `cd openaev-front && yarn vitest run src/__tests__/components/common/import src/__tests__/admin/components/assets/endpoints` and expect FAIL.
- [ ] **Step 3: Implement.**
  - When `isFeatureEnabled('MARKING')`, `ImportUploaderEndpoints` uses `importEndpointsWithMarkings` and opens `ImportReportDialog` with:
    - `report`;
    - `columnLabels` for the 14 endpoint columns;
    - `endpointImportReasons` labels and messages;
    - `downloadFileName="EndpointsSkipped.csv"`;
    - `summary` = "Markings created: " + the created markings as chips.
  - It refreshes when `import_created > 0`.
  - Otherwise it keeps today's flow.
  - Add the English keys to `en.json`.
- [ ] **Step 4:** Run the same vitest command and expect PASS. Then `yarn lint && yarn check-ts` and expect no error.
- [ ] **Step 5: Manual check** (design §8 manual scenario) on a dev instance with two tenants.
- [ ] **Step 6: Commit** `feat(marking): show the endpoint import report with markings (#8776)`. Then tell the user to run `SUBSCRIPTION_KEY=<DeepL key> yarn auto-translation:all` and `yarn i18n-checker`.
