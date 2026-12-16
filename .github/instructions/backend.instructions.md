---
applyTo: "openaev-api/src/main/java/**/*.java,openaev-model/src/main/java/**/*.java,openaev-framework/src/main/java/**/*.java"
description: "Backend Java/Spring review rules: scope, layering, entities, transactions, services, naming"
---

# Backend Rules

Rules apply to code a PR adds or changes. Legacy code is not refactored retroactively.

## Modules and packages

- Never add code in `openaev-framework` (deprecated).
- Never add controllers, DTOs or mappers in `io.openaev.rest` (legacy). New API code goes in `io.openaev.api.*`.

## Scope of a PR

- No unused code: every added class, method, field and constant has a caller in the PR. No commented-out block, no unreachable branch.
- Reuse the existing method, helper, constant, enum or composer before adding one.
- No repetition: the same production logic written twice that would change for the same reason is blocking. Tests and look-alike code that changes for different reasons are fine.
- Injector contract JSON (content, fields, target types, the copy stored in a step) is read through one shared class with constants for the keys; never parse it in a service.
- No undecided concept: no default value, option or notion nobody asked for (e.g. an `isOffered()` that also accepts `null`).

```java
// Wrong: same mapping in two services
var name = "%s-%s".formatted(scenario.getName(), suffix); // in ScenarioService and in ExerciseService
// Right: one shared method, both call it
var name = copyName(scenario, suffix); // one shared helper, called by both
```

## Layering: controller → service → repository

- Controller: validate (`@Valid`), map Input, call **one** service method, map result to Output. Never inject a repository, hold a business rule, catch or translate an exception, or chain service calls with logic in between.
- Service: business rules and transactions; calls other services and **its own** repository only (`ScenarioService` → `ScenarioRepository`). Never return an `*Output`, never build HTTP (`ResponseEntity`, `ResponseStatusException`, servlet types).
- Another aggregate's data → call its service. A repository method needed elsewhere is exposed by its owning service in the same commit.
- Child entities without their own service (join tables, e.g. `ScenarioTeamUser`) belong to the parent aggregate's service.
- An endpoint needing several service calls is a missing service method.
- All SQL, JPQL and Criteria specifications live in repositories (Flyway migrations excepted).
- Services throw a domain exception from `io.openaev.rest.exception`; the HTTP status is set only in `RestBehavior`. A new exception type gets its `@ExceptionHandler` there.
- Utils hold static methods only, no state.

```java
// Wrong: controller uses a repository and holds logic
public ScenarioOutput get(String id) {
  Scenario s = scenarioRepository.findById(id).orElseThrow();
  if (s.isDeleted()) throw new ResponseStatusException(NOT_FOUND);
  return toOutput(s);
}
// Right
public ScenarioOutput get(String id) { return toOutput(scenarioService.scenario(ctx, id)); }
```

## Controllers (`io.openaev.api.*`)

- Never return a JPA entity from an endpoint: return an `*Output` record built by `{Entity}Mapper`.
- Tenant-scoped data: routes on `TENANT_PREFIX + "/{entities}"` only, no `/api/{entities}` alias.
- Every endpoint has `@AccessControl` + `@Operation`. `@LogExecutionTime` only on endpoints at risk of being slow.
- Preview feature: check `PreviewFeatureService.isFeatureEnabled(...)` in the endpoint and throw `ElementNotFoundException` when off; no Spring `@Conditional`.
- URI: lowercase, hyphens, nouns. Search is `@PostMapping("/search")`, create returns `201`, delete `204`.
- Copying input into an entity or an entity into an output happens in the mapper, never in a service. The mapper fills every output field.

```java
// Wrong
@GetMapping("/{id}") public Scenario get(@PathVariable String id) { return scenarioService.scenario(ctx, id); }
// Right
@GetMapping("/{id}") public ScenarioOutput get(@PathVariable String id) { return toOutput(scenarioService.scenario(ctx, id)); }
```

## Entities

- Base class per scope (tenant, platform, dual-scope): see multi-tenancy rules.
- Audit timestamps: `Auditable` + `AuditableListener`, never `@CreationTimestamp` / `@UpdateTimestamp`.
- Column `{entity_singular}_{field}` with the same `@JsonProperty`. Tenant relation always `@JsonIgnore`.
- Collections are mutable (`new ArrayList<>()`), never `List.of()`.
- Several kinds of one thing with their own fields: one table, one class per kind (`@Inheritance(SINGLE_TABLE)`, as `Asset` / `Endpoint`).
- No business logic in entities: no computed `@JsonProperty` getter, stream, branching, state machine or static factory. A one-expression getter on own fields is fine (`isDeleted()`). Don't add to or extend legacy ones (`Inject`, `Exercise`, `User`...).

## Transactions and Hibernate

- Use `org.springframework.transaction.annotation.Transactional`, never `jakarta.transaction.Transactional`.
- Services: `@Transactional(rollbackFor = Exception.class)`; read methods `@Transactional(readOnly = true)`.
- `@Transactional` does not apply on a self-call: put the transactional method in another bean.
- Background tasks declare `@Transactional` explicitly (no OSIV outside controllers).
- Never call a setter on a managed entity in a read path, even under `readOnly = true`: pass display-only values to the mapper.
- `deleteById()` selects first: a native `@Modifying @Query` delete is allowed for hot paths only under the orm rules.
- Prefer unidirectional relationships.

```java
// Wrong: self-call, no transaction opens
public void importAll(List<Input> inputs) { inputs.forEach(this::importOne); }
@Transactional public void importOne(Input input) { ... }
// Right: importOne lives in ScenarioImportService, injected and called from here

// Wrong
scenario.setStatus(computedStatus); return toOutput(scenario);
// Right
return toOutput(scenario, computedStatus);
```

## Services

- `@Service @RequiredArgsConstructor`, `private final` fields; never field `@Autowired`.
- Fail fast: `Objects.requireNonNull()`, throw a domain exception instead of logging and going on.
- One role per service; split when methods have different jobs or transaction rules.
- A use case orchestrating several aggregates (export, import, duplication) gets its own service named after it (`ScenarioToExerciseService`).
- A long method reads like a recipe: named private steps, plain loops, no generic `Supplier`/`Consumer` machinery.
- A rule every save or delete of an entity needs goes in one JPA listener or DB trigger, not in each service.
- A rule that depends on a type lives on its enum, not in an `if` chain.
- Notifications go through `NotificationResourceCatalog` + `NotificationTriggerEventType`; never alert users directly.

## Repositories

- New repositories extend `Repository<T, ID>` and declare only used methods; add `JpaSpecificationExecutor` for search.

## Code quality

- Entities `@Getter @Setter`, never `@Data`. New DTOs are records.
- `@Slf4j`, never `System.out.println`, no sensitive data in logs.
- `Optional` for a value that may be absent; `final` fields and unmodifiable collections (except entity collections).
- Method names start with a verb (`get`, `filter`, `delete`...). Conversions may use `to`/`from` (`toInject`, `fromEmail`).
- Javadoc only for what the signature does not say; never paraphrase the method name.
- Compute a value once and pass it; never repeat the same `.formatted(...)` expression.

```java
// Wrong
public List<Inject> injects(Scenario s) { ... }   /** Updates a tenant. */ void tenant(Tenant t)
// Right
public List<Inject> getInjects(Scenario s) { ... }  void updateTenant(Tenant t)
```
