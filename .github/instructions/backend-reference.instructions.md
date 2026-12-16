---
applyTo: "openaev-api/src/main/java/**/*.java,openaev-model/src/main/java/**/*.java,openaev-framework/src/main/java/**/*.java"
description: "Backend how-to for coding agents: file layout, DTO and mapper templates, section order, formatting"
excludeAgent: "code-review"
---

# Backend Reference

How to build backend code that follows `backend.instructions.md`.

## Layers

| Layer | Does |
|---|---|
| API (`io.openaev.api.*`) | validate, map Input, call one service method, map result to Output |
| Service | business rules, transactions, its own repository |
| Repository | data access, all SQL / JPQL / Criteria; Flyway migrations live in `io.openaev.migration` |
| Entity | state + JPA mapping |
| Utils | static methods |

Legacy code (`io.openaev.rest.*`, existing services) is migrated progressively to `io.openaev.api`, never retroactively by an unrelated PR.

## New controller

- `@RestController @RequestMapping("/api/{entities}") @RequiredArgsConstructor`.
- Section comments: `// -- CREATE --`, `// -- READ --`, `// -- UPDATE --`, `// -- DELETE --`.

## DTOs and mapper

For each entity exposed via REST, in `io.openaev.api.{feature}`:

- `dto/{Entity}Input.java`: record for the request body (`@JsonProperty`, `@NotBlank`...).
- `dto/{Entity}Output.java`: record for the response (output rules in `api.instructions.md`).
- `{Entity}Mapper.java`: utility class, `private` constructor, static `toOutput(Entity)` and optionally `fromInput(String id, Input)`. A `@Component` only when it needs another bean (e.g. `ObjectMapper`).

```java
public record {Entity}Input(
    @JsonProperty("entity_name") @NotBlank String name,
    @JsonProperty("entity_description") String description) {}

public record {Entity}Output(
    @JsonProperty("entity_id") @NotBlank String id,
    @JsonProperty("entity_name") @NotBlank String name,
    @JsonProperty("entity_description") String description) {}

public class {Entity}Mapper {
  private {Entity}Mapper() {}
  public static {Entity}Output toOutput({Entity} entity) { ... }
}

// Controller, with a static import of toOutput
public {Entity}Output findById(...) { return toOutput(service.findById(id)); }
public Page<{Entity}Output> search(...) { return service.search(input).map({Entity}Mapper::toOutput); }
```

## Services

- Section comments in this order: `// -- LIST --`, `// -- SEARCH --`, `// -- CREATE --`, `// -- UPDATE --`, `// -- DELETE --`, `// -- OPTIONS --`.
- `jakarta.transaction.Transactional` lacks `rollbackFor` and `readOnly`: that is why only Spring's is used.

## Why no setter in a read path

With OSIV the Hibernate session outlives the controller's read-only transaction. A later write transaction on
the same thread (e.g. the spring-session JDBC save at response commit) flushes the dirtied entity; if the row
changed in between, the flush throws `StaleStateException` and the GET returns 500.

## Lombok

- DTOs: `@Builder` is fine on legacy classes; new DTOs are records.

## Formatting

After editing Java files, run `.\scripts\hooks\format-java.ps1` (Windows) or `./scripts/hooks/format-java.sh` (Unix). `OK` means success.

## Method names

A conversion method may also use a verb prefix such as `convert`.
