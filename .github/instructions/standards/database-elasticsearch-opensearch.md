# ElasticSearch/OpenSearch

> Source: [Notion — ElasticSearch/OpenSearch](https://app.notion.com/p/26a8fce17f2a80ec8e9ae2beb976eb02) · Area: Databases / Search Engine · Status: Mandatory

## Code and development

To manage and understand the engine, see `ElasticService.java` and `OpenSearchService.java`:

- `EngineService.java` lists all the methods used. If you update a method, update it in both services.
- Indexing runs every 15 seconds for each model, so widgets get real-time data in ES (`bulkProcessing`). It does not fetch all the data from the tables. It only fetches data changed since the `updated_at` date saved in the `indexing_status` table, and uses it to build each attribute of the ES object.
- Configuration is in `application.properties`.

## Implementing or updating a dimension, filter, breakdown or column

Follow this example.

### Back end

- ElasticSearch object: `EsSimulation.java`, `EsBase.java`
  - "Direct" attributes come from the PostgreSQL table itself: `name`, `description`, ...
  - "Side" attributes come from relationship tables (many-to-many, many-to-one, ...): `base_tags_side`, `base_simulation_side`, ...
    - Always set the id(s) in a "side" attribute.
    - Widgets convert ids automatically through `base_representative` (`EsXXX.java`) and `resolveIdsRepresentative` in the engines. If no ES object exists yet, create one (see `EsTag` for an example).
  - "Denormalized" attributes hold values that have no ids, such as status or platforms: `base_platforms_side_denormalized`, ...
  - Add the object in `EsBase.java`.
- PostgreSQL indexing query for ElasticSearch: `ExerciseRepository.java` → `findforIndexing`.
- Bind the ES and PostgreSQL objects: `SimulationHandler.java`, `Handler.java`, `RawSimulation.java`.
- To re-index the ES object at startup, delete its index, for example `V4_16__Force_es_reindex_injects.java`. A full re-index is needed whenever you add, update or delete attributes of the ES object.
- **Update the model to keep objects in sync:**
  - `Exercise.java` (`@UpdateTimestamp` and `@CreationTimestamp`): updates the date when "direct" attributes of the PostgreSQL table change.
  - `Exercise.java` (`setTags` method), or the service: updates the table's date when "side" or "denormalized" attributes are added or deleted. **If this does not work, use one of the two solutions below:**
    - `ExerciseRepository.java` → `findforIndexing` → `GREATEST(XXX) as XXX_updated_at`: check all the update dates, so that all the data the ES object needs is fetched.
    - `V4_23__Force_es_reindex` → trigger: when a linked object is deleted, there is no simple way to get an update date. For now, a trigger sets the update date of the ES object so that its data is refreshed.

### Front end

- Add new dimensions: `FilterFieldBaseEntity.tsx` → `const ENTITIES`.
- Add new filters to a dimension: `AuthorizedPerspectives.ts`, `useRetrieveOptions.tsx`, `useSearchOptions.tsx`.
- Add a new breakdown: this is automatic once the attribute is added to `EsXXX.java`.
- Add a new column: `ListWidget.tsx`.
- Don't forget the translations and the api-types.

### Example PRs

- [Commit 90275ff](https://github.com/OpenAEV-Platform/openaev/commit/90275ffd7a802e3431db3a78f21c012986ba0749)
- [PR #3830](https://github.com/OpenAEV-Platform/openaev/pull/3830)
- [PR #3891](https://github.com/OpenAEV-Platform/openaev/pull/3891)
- [PR #3939](https://github.com/OpenAEV-Platform/openaev/pull/3939)

## TODO

- After the GTM and the first feedback, discuss whether to reinforce ES or study other solutions:
  - Specific tests for indexing.
  - A tool to help build the SQL indexing queries for ES is in progress: [OpenAEV-Platform/openaev at poc/tool_es_index_query](https://github.com/OpenAEV-Platform/openaev/tree/poc/tool_es_index_query).
  - Discuss the complexity, performance and maintainability of the solution.
  - `updated_at` is not the object's true update date, which causes issues with some widgets. Create a new attribute to separate the real update date from the indexing update date.
  - Possible POCs: full Postgres? A replica instance? Other databases?
  - Be careful with performance when you develop a new breakdown.
