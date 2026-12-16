# Drafts: reusing the existing Threat Arsenal API and UI

> [!WARNING]
> **Written for option E only** of the [draft spike](./draft-entity-spike.md): drafts in their own typed tables,
> the design of [tech-design.md](./tech-design.md) §2 onward. With option A (tech design §10), a draft already is a
> `payloads` row and the bridge of §1 would not be needed.

**Status**: spike notes, read-only exploration of `main` (HEAD `6bb3cd0fb8`). Complements the spike's §4.5 (API),
§4.6 (frontend) and §4.9 (rebase): what drafts can take from the code already there, and what is new.

**Principle**: a draft **speaks the action's language**. Its content goes in and out in the shapes the Threat
Arsenal already uses (`ThreatArsenalActionUpdateInput`, `ThreatArsenalActionFullOutput`,
`PayloadVersionChangeOutput`, `PayloadContentChangeOutput`); only the draft's own state (name, status, author,
reviewer, base) is new. Then the form, the overview, the diff and the history in the frontend take a draft with no
new adapter, and the backend reaches the existing services through one bridge.

---

## 1. The bridge: a transient `Payload` built from the draft

Every backend service a draft needs is typed to `Payload`, none to an interface. Rather than widening them all, the
draft is turned into an **unsaved `Payload`** of the right subclass, as the importer already does:

```mermaid
flowchart LR
  D[PayloadDraft] -->|PayloadDraftMapper| CI[PayloadCreateInput]
  CI -->|PayloadCreationService.toPayload<br/>not saved| P[transient Payload]
  P --> V[validation]
  P --> C[PayloadChangeKind.of<br/>diff and bump]
  P --> O[ThreatArsenalMapper.toThreatArsenalActionFullOutput<br/>draft content output]
  P --> M[three-way merge<br/>rebase §4.9]
  D -->|PayloadDraftMapper| UI[ThreatArsenalActionUpdateInput]
  UI --> PUB[ThreatArsenalService update / create<br/>PayloadCustomizationService.customize<br/>publish]
```

- `PayloadCreationService.toPayload(ctx, tenant, PayloadCreateInput)`
  (`rest/payload/service/PayloadCreationService.java` l.72) builds "the payload the input describes, not saved": it checks the architecture, copies the properties into
  the right subclass and resolves the executable / file-drop document in the tenant.
- `PayloadDraftMapper` is the only new mapping code: draft ↔ `PayloadCreateInput` / `ThreatArsenalActionUpdateInput`.
  The mirror sync test (spike §5) covers it.
- Option E only: in options A and E′ the draft already is a `Payload` row, so the bridge is not needed.

## 2. Backend

| Need | Existing code | Reuse | What to add |
|---|---|---|---|
| Draft input (save, edit) | `ThreatArsenalActionCreateInput` / `ThreatArsenalActionUpdateInput` (`api/threat_arsenal/dto/`, sealed `CommonActionInput`): one record for every payload type | **As is**, wrapped: `PayloadDraftInput { draft_name, draft_content: ThreatArsenalActionUpdateInput }` (create input for a new payload) | The wrapper record |
| Validation at every save (decision 8) | Bean validation on those records; `PayloadUtils.validateArchitecture`, `validateDocumentArguments`; `toPayload`; the `executionArch` / `expectations` checks, **private** in `ThreatArsenalService.updateActionPayloadBased` (l.298-319) | **Extract** | One public `ThreatArsenalActionValidator` called by the direct save and the draft save (spike §8, "one shared validator"). Also add `@Valid` on `arguments` / `prerequisites`, missing today for both paths |
| Draft content output | `ThreatArsenalActionFullOutput` and `ThreatArsenalMapper.toThreatArsenalActionFullOutput(Payload, id, labels, attackPatternIds, domainIds, tagIds)` (`utils/mapper/ThreatArsenalMapper.java` l.210) | **As is**, on the transient `Payload`; the draft passes its own id, a label map from its name, and its join-table ids | `PayloadDraftOutput { draft_* state, draft_content: ThreatArsenalActionFullOutput }` |
| Diff and bump of a draft | `PayloadChangeKind.of(before, after, patterns)`, `PayloadVersionChangeMapper.toOutputs`, `PayloadVersionChangeOutput { change_field, change_before, change_after }` | **As is**, on the transient `Payload` against `draft_copied_from` | `GET …/drafts/{draftId}/changes` returning the same output plus the bump (`PayloadChange.kind()`). No endpoint compares two arbitrary versions today, and none diffs unsaved content |
| Publish | `ThreatArsenalService` update / create, `PayloadCustomizationService.customize`, `PayloadLocalVersioning.addVersion`, `PayloadService.saveWithContract` | **As is**, fed by `PayloadDraftMapper` → `ThreatArsenalActionUpdateInput` (spike §4.3) | Nothing: the version, its number, contract and `SAVE` history come from the normal path |
| Rebase (spike §4.9) | `PayloadCustomizationMerge` (fields from the fixed `CustomizableField` enum, 7 fields, blocks `EXECUTION` / `PLATFORMS`); `MergeChoice`, `MergeStatus` (`service/catalog/merge/`, shared with scenarios); `PayloadChangeKind.since` | **Extract** the engine; `MergeChoice` / `MergeStatus` **as is** | A three-way engine over canonical-tree keys and blocks, used by both the customized-copy update and the draft rebase. `ScenarioMerge` is a separate JSON-tree merge tied to scenarios: not shared |
| Rebase output / input | `PayloadCustomizationUpdateOutput`, `PayloadFieldUpdateOutput { field_name: CustomizableField, field_block, field_base, field_applied, field_local, field_status }`, `PayloadCustomizationUpdateInput { update_payload_id, update_choices }` (`EDIT` already allowed) | **With a type change**: `field_name` and `field_block` become the wider draft field and block sets | Edits map for `EDIT` (`ScenarioUpdateInput` already has `scenario_update_edits`) |
| History | `POST …/threat_arsenals/{actionId}/history/search` (`api/catalog/ContentHistoryApi.java`), `ContentHistoryService.payloadHistory`, `PayloadContentChangeOutput` / `ContentChangeOutput` | **As is** for the endpoint and outputs | The `DRAFT_*` actions, the nullable version, `content_change_draft` / `_draft_name` / `_comment` in `ContentChangeOutput`, and the query by draft (spike §4.8) |
| Draft search, review queue | Threat Arsenal search (`ThreatArsenalService.searchInjectorContracts`) works on **injector contracts**: not reusable, a draft has none. Generic: `SearchPaginationInput`, `PaginationUtils.buildPaginationCriteriaBuilder(…, Class<T>)`, `SearchPaginationInputMapper.translateFields` | **Generic parts as is** | `POST …/drafts/search` on `PayloadDraft`, following the payload search (`PayloadService.searchPayloads`); the same `action_*` filter keys translated to draft columns, so the frontend filters keep their names |
| Versions, "Copied from vX" | `GET …/{actionId}/versions` → `PayloadVersionOutput { payload_id, payload_action_id, payload_version, … }` | **As is** | The draft output carries `draft_copied_from_action_id` (the action of `draft_copied_from`, computed, not stored) so the UI links to that version as it links any version |
| Rights | `@AccessControl` with `Action`, `ResourceType.THREAT_ARSENAL`, grants on the identity | **As is** | `Action.APPROVE` (spike §4.4) |

**Routes**: the existing controllers use `/api/threat_arsenals` (and the tenant-prefixed form), not
`threat-arsenal`; the draft routes of spike §4.5 follow the same base: `/api/threat_arsenals/drafts…` and
`/api/threat_arsenals/{actionId}/drafts`.

## 3. Frontend

Paths under `openaev-front/src/`; `TA` = `admin/components/threat_arsenal/`.

| Need | Existing component | Reuse | What to add |
|---|---|---|---|
| Edit a draft's content | `TA/ThreatArsenalActionForm.tsx`: one react-hook-form + zod form for every type, props `onSubmit`, `initialValues`, `editing`, `filigranValues`; makes no API call | **With props**: the buttons are hard-coded today (Cancel + Create / Update, disabled when `!isDirty`, l.349-363) | A `submitActions` slot (or a list of `{label, onClick}`) for **Save draft**, **Submit for review**, **Publish**; the zod validation stays as is, since a draft is always complete (decision 8) |
| Form values from a draft | `TA/utils/actionFormValues.ts`: `buildInitialValues(ThreatArsenalActionFullOutput, name)`, `toActionInput` | **As is**: the draft content output is a `ThreatArsenalActionFullOutput` | Nothing |
| Edit drawer | `TA/ThreatArsenalActionEditDrawer.tsx` + `TA/hook/useActionEdit.ts` | **With a prop**: what `onSubmit` calls | A `DraftEditDrawer` of a few lines, or a `mode` prop |
| Show a draft read-only | `TA/ThreatArsenalActionOverview.tsx` (takes a `Payload`-shaped object); `TA/catalog/CatalogPayloadVersionPreview.tsx` already reuses it for content that is not installed, through a local `toPayload` | **As is**, with the same `toPayload` pattern | Nothing new beyond that adapter |
| Drafts section in the action drawer | `TA/ThreatArsenalInformationDrawer.tsx`: FDS `Tabs`, panels from a `Record<string, () => ReactNode>` map (l.111-127); `useOpenedAction` deep links (`?tab=`) | **As is**: one map entry and one `TabsTrigger` | A `drafts` tab and its list |
| Review screen, "what this draft changes" | `TA/versions/VersionChanges.tsx` (`changes: PayloadVersionChangeOutput[]`, `beforeVersion`, `afterVersion`), `components/common/update/ChangesTable.tsx`, `TextDiff`, `textDiffRuns` | **As is**, fed by the draft changes endpoint; labels "v1.1.0" / "Draft *name*" | The bump line ("1.1.0 → 1.2.0") as `ContentHistoryTable` already formats it; Approve / Reject buttons |
| Rebase dialog (spike §4.9) | `TA/customization/PayloadUpdateDialog.tsx` + `useCustomizationUpdate.ts` (endpoint hard-wired, no `EDIT`), `BlockSide`, `fieldUpdates.ts` (labels of the 7 fields); shared `components/common/update/ConflictChoice.tsx`; scenario side: `scenarioUpdateTargets.ts` (`ScenarioUpdateTarget`: labels + `preview()` / `apply()`), `ScenarioConflicts.tsx` (keep / take / **edit**, keep all / take all), `useScenarioUpdate.ts` | `ConflictChoice`, `TextDiff`, `ChangesTable` **as is**; the payload dialog **refactored** | A `PayloadUpdateTarget` like `ScenarioUpdateTarget`, with two instances: "update a customized copy" and "rebase a draft"; the Edit choice taken from `ScenarioConflicts`; field labels extended to every field |
| History tab | `TA/history/PayloadHistoryTab.tsx`, `components/common/content_history/useContentHistory.ts` (generic), `ContentHistoryTable.tsx` (`ACTION_LABELS` typed on the generated enum, l.16-24) | **With small changes** | Labels of the `DRAFT_*` actions (the typed `Record` fails the build until they are added), a row with no version, the "versions / drafts / all" filter |
| "Has a draft" on cards and rows | `TA/card/ThreatArsenalCard.tsx` on `MarketplaceCard` (`banner`, `info[]`, `footerStart` slots), `useThreatArsenalCardBanner.tsx`, `TA/list/ThreatArsenalListRow.tsx` | **As is**, through the slots | A field in `ThreatArsenalAction` (draft count, submitted count) |
| "Waiting for review" filter and counter | `TA/page/ThreatArsenalSidebar.tsx` (`FacetSidebar`), `fetchThreatArsenalFacetCounts`, `TA/hook/useActiveActions.ts` | **With a facet** on the listed actions (those with a submitted draft) | The count in the facet-counts output |
| Review queue of drafts of **new** payloads | The list page shows injector contracts; `MarketplaceCatalogTabs` has a fixed `active / available` pair | **Not reusable** as is: such a draft has no contract to list | A small list of drafts (name, author, status, date) on the draft search, opening the review screen |
| Status chip | `TA/utils/threatArsenalStatusUtils.ts` (`STATUS_LABEL_MAP`, `STATUS_CHIP_SEVERITY`), FDS `Chip` | **With entries** | `DRAFT`, `SUBMITTED`, `REJECTED`, `PUBLISHED` in the maps |
| Submit, approve, discard confirmations | `components/common/DialogConfirmation.tsx` (`text`, `submitLabel`, `submitColor`, `extraContent`), `DialogDelete` | **As is** | Nothing |
| Reject with a reason | `TA/revocation/` revoke dialog and `useRevokeForm` (reason field) | **Pattern**, same shape | A reject dialog |
| Delete payload with drafts (decision 10) | Delete dialog in `TA/ThreatArsenalActionPopover.tsx` l.199-204 (`DialogDelete`) | **As is**, with `extraContent` | "This payload has 3 drafts (1 in review)" |
| Action menu entries | `TA/ThreatArsenalActionPopover.tsx`, FDS `Menu` (Duplicate, Customize, Update, Delete, Revoke…) | **As is** | "New draft", and Duplicate / Customize going to a draft without `APPROVE` |
| Rename a draft | No inline-rename component exists in `admin` or `components` | **Not reusable** | Either a new inline editable title, or a small dialog with `DialogConfirmation` + a text field (no new component) |
| API calls and types | `actions/threat_arsenals/threatArsenal-actions.ts` (`simpleCall`, `simplePostCall`…), `utils/api-types.d.ts` generated by `yarn generate-types-from-api` | **As is** | The draft calls in the same file; types regenerated, never written by hand |
| Gating | CASL ability on `Action` / `ResourceType` | **As is** | The `APPROVE` action |

## 4. Summary

- **Reused as is**: the content input and output DTOs, the diff output, the publish path, `MergeChoice` /
  `MergeStatus`, the history endpoint and outputs, the generic search helpers; in the frontend the form values,
  overview, diff table, conflict choice, history hook, card slots, confirmation dialogs, drawer tabs, API layer.
- **Reused after a small change**: the form (configurable buttons), the history table (draft labels, no version),
  the status maps, the field-update DTO (wider field set).
- **Extracted, then shared** (one change serves both features, so they cannot drift): the action validator, the
  three-way payload merge engine and its dialog (`PayloadUpdateTarget`, after `ScenarioUpdateTarget`).
- **New**: `PayloadDraftMapper`, the draft entity, service and controller, the draft search, the review queue list
  for new-payload drafts, the reject dialog, and the rename control.
