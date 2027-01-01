# Code Standards

> Source: [Notion — Code Standards](https://app.notion.com/p/1c48fce17f2a8038ab6ff70ceec52fba) · Area: Back-end · Status: Mandatory

## DTOs (Data Transfer Objects)

Use DTOs to **decouple the internal entity structure** from the data exposed by the API. Never expose JPA entities directly through controllers.

- **Input DTOs**: `UserCreateInput`, `UserUpdateInput`
- **Response DTOs**: `UserOutput`

> **Rule:** any input or output of a controller must go through a DTO.

DTOs should also be immutable, so use `@Builder` and `@Value`. See [Choosing between @Value and @Data with @Builder in Java](https://neemo.medium.com/choosing-between-value-and-data-with-builder-in-java-4da893ba6823).

## Swagger and frontend type generation

Swagger/OpenAPI is used to generate frontend types, so API models must be **explicit and consistent**.

**Common issue:** in the `LessonsCategory` entity, `lessons_categories_questions` is a `LAZY` relation meant to return only a list of IDs, but Swagger may infer it as a list of full objects.

**Solution:** override the type with the proper annotation:

```java
@ArraySchema(schema = @Schema(type = "string"))
private List<LessonsQuestions> lessonsCategoriesQuestions;
```

> Always be explicit in schema annotations to avoid type mismatches in the frontend.

## Layering (repository / service)

### Entity access

Whenever you work with an entity (modify, copy, delete, etc.), you **must fetch it through a repository or service**. Never work from an ID alone.

### Structural conventions

- A **repository is only called by its own service**. Example: `TagRepository` is only used inside `TagService`.
- A **service only calls other services**, never unrelated repositories.

This keeps the architecture clean, maintainable and testable.

## Utilities

Utility classes (`*Utils`) contain **only static methods and constants**. No business logic or state.

## Hibernate: transaction management

### Golden rule: use the declarative `@Transactional` approach

Use declarative transaction boundaries in Spring to avoid programming errors. Used at class level, the annotation sets a default for all methods of the declaring class (and its subclasses); alternatively, each method can be annotated individually.

On a method:

```java
@Transactional
public Entity createEntity() { }
```

On a class:

```java
@Transactional
public class EntityFactory {
  public Entity createEntity() { }
}
```

Details: [Spring reference — Using @Transactional](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html).

> **Important:** this only works on injected Spring singletons or on POJOs obtained via `@Bean`-annotated methods.

### Transaction boundaries

With default settings, a transaction *begins* when an annotated method (or a method of an annotated class) starts and is *committed* when the method ends, making the whole code path atomic.

By default, annotated methods run within the ambient transaction if one was already created lower in the call stack: there is a single transaction even when several annotated methods call each other.

> **Note:** transactions do not roll back automatically when an exception occurs within their boundaries. Use the explicit `rollbackFor` attribute to get this behaviour.

### Dos and don'ts

- **Do** use the defaults whenever possible (most situations).
- **Do** set `rollbackFor` in critical sections where atomicity is paramount (e.g. file import).
- **Don't** change the default propagation type unless explicitly necessary: it breaks the caller's expectations.
- **Don't** call an annotated method from a method of the same object: it will (unintuitively) not start a transaction.

### Troubleshooting: `LazyInitializationException`

Read more: [Spring reference — Declarative transaction demarcation with Hibernate](https://docs.spring.io/spring-framework/reference/data-access/orm/hibernate.html#orm-hibernate-tx-declarative).

A fetched Hibernate entity has a lazy-loaded attribute, and we call its getter.

**Symptom**

```java
entity.getRelation();
```

```text
Exception in thread "main" org.hibernate.LazyInitializationException: could not initialize proxy - no Session
```

**Explanation**

`entity` is a Hibernate *proxy object*. It hides the actual (currently null) relation attributes behind a mechanism that lets the ORM issue a new query and cache the resulting objects.

Hibernate can only do this within a *session*: an ambient context that tracks which entities were fetched, which are cached, etc. The getter was called while no session was running.

Spring Boot uses a controversial pattern called *Open Session In View* (OSIV), which starts a session for controller methods. See [Baeldung — Open Session In View](https://www.baeldung.com/spring-open-session-in-view).

- **In a call stack starting from a controller method, Hibernate proxies can expand their proxied relations, including lazy-loaded ones, seamlessly.**
- **You may assume that controller methods manage a Hibernate session implicitly from their start to their return.**

This is not the case in background tasks: there, the transaction scope (and the implied session) must be declared explicitly somewhere in the call stack.

**Solution**

Hibernate sessions are defined automatically by `@Transactional` boundaries. Through a controller method, the implicit OSIV session lets you query through proxies until the method returns, which is usually enough for API use cases.

In background tasks, where this error is much more frequent because no session runs implicitly, open a transaction scope that covers all the database work, including fetching the initial entities and crawling the proxied attributes.

This is a judgement call, but it may be desirable to start the transaction scope as early as possible, i.e. on the background task's root method:

```java
package io.openaev.scheduler.jobs;

import ...

@Component
@RequiredArgsConstructor
@Slf4j
@DisallowConcurrentExecution
public class ManagerIntegrationsSyncJob implements Job {
  private final ManagerFactory managerFactory;

  @Override
  @Transactional(rollbackFor = Exception.class)
  @LogExecutionTime
  public void execute(JobExecutionContext jobExecutionContext) throws JobExecutionException {
    try {
      managerFactory.getManager().monitorIntegrations();
    } catch (Exception e) {
      throw new JobExecutionException(e);
    }
  }
}
```

Catching `Exception` here is allowed only to wrap it in `JobExecutionException` with its cause. See rule 8 in [Exceptions in Java](backend-exceptions-in-java.md).

### Troubleshooting: no transaction is running (breaks `EntityManager` usage)

Sometimes `@Transactional` boundaries seem declared, yet there is no ambient transaction scope.

**Check that the annotated method is not called from another method of the same class.**

Spring processes annotations only when calls go through its proxies (distinct from Hibernate proxies). All classes instantiated by the Spring Boot startup routine (annotated `@Component`, `@Service`, `@Repository`, etc.) and obtained through Spring injection (constructor, `@Autowired`, etc.) are thin proxies that let Spring intercept method calls and process annotations such as `@Transactional`.

**Calling an annotated method from another method of the same instance is a plain POJO call that bypasses the Spring proxy.** IntelliJ is good at detecting this programming error.

Likewise, class- or method-level `@Transactional` annotations do not work when the instance was created as a POJO (via its standard constructor) rather than by Spring.

## Hibernate: relationships

Bidirectional relationships can cause serialization issues (e.g. infinite loops with Jackson).

Recommended practices:

- Prefer **unidirectional relationships** when possible.
- Use `@JsonIgnore`, `@JsonManagedReference` or `@JsonBackReference` wisely.
- Always review your `cascade` and `mappedBy` configuration.

> Hibernate will let you shoot yourself in the foot: prevent that by being explicit.

Recommended reading: [Boostez les performances de votre application Spring Data JPA](https://blog.ippon.fr/2017/07/19/boostez-performances-de-application-spring-data-jpa/).

## Hibernate: collection attributes on JPA entities

A JPA entity type is a class annotated with `@Entity` and mapped to a database table.

Collection attributes must be declared with generic, abstract types (`List<>`, `Set<>`, etc.):

```java
@Entity
@Table(name = "foos")
public class Foo implements Base {
  @OneToMany(mappedBy = "foo", fetch = FetchType.LAZY)
  private List<Bar> bars = new ArrayList<>();
}
```

> Before Hibernate 7 (OpenAEV is still on 6), assigning an immutable collection to an entity attribute causes an exception:
>
> ```text
> java.lang.UnsupportedOperationException
> ```
>
> This Hibernate bug is tracked in [HHH-1914](https://hibernate.atlassian.net/browse/HHH-1914) and [hibernate-orm#9601](https://github.com/hibernate/hibernate-orm/pull/9601).

**Values assigned to collection attributes of JPA entities must be mutable. Never assign immutable collections to them.**

Don't:

```java
Foo newFoo = new Foo();
newFoo.setBars(
    List.of(      // immutable collection assigned directly to the attribute
        new Bar() // causes an exception before Hibernate 7
    )
);
```

Do:

```java
Foo newFoo = new Foo();
newFoo.setBars(
    new ArrayList<>( // mutable collection
        List.of(     // an immutable collection is fine as the constructor argument,
            new Bar() // since the result is a mutable collection
        )
    )
);
```

## Hibernate: `deleteById`

> Decision made on 2025-10-29.

The default `deleteById(String id)` of a Hibernate repository first performs a `SELECT` in the database. Depending on the deleted resource and its relationships, this can have a huge performance impact.

For instance, when relaunching an Atomic Testing, calling `deleteById` on the previous instance of the underlying inject could take up to several minutes. The fix below brought it down to 200 ms.

**If, and only if,** you have performance issues when deleting, you may use a native query in your repository instead:

```java
@Modifying
@Query(
    value = "DELETE FROM asset_agent_jobs j WHERE j.asset_agent_id = :assetAgentJobId",
    nativeQuery = true)
void deleteById(@Param("assetAgentJobId") @NotBlank String assetAgentJobId);
```

> **Be very careful:** this completely bypasses the entity's annotations: no cascade, no orphan removal, etc. If cascade deletes are needed, make sure they are defined on the foreign key in the database itself so they still happen.

## Hibernate: `ON DELETE SET NULL`

Some relationships in OpenAEV are designed as `ON DELETE SET NULL`: when the referenced entity is deleted, the referencing side sets `null` in the corresponding column instead of being deleted too.

In Java, **with bidirectional relationships**, the referencing side must be managed explicitly, or a `TransientObjectException` may occur (see [openaev#5140](https://github.com/OpenAEV-Platform/openaev/issues/5140)).

To handle this generically, use the custom `@OnDelete(fieldName, [action])` annotation. It designates the field on the referencing side to which the given `action` applies.

```java
@Entity
public class DependencyItem {
  @OneToOne(mappedBy = "dependencyItem")
  @io.openaev.annotation.OnDelete(
      action = OnDeleteAction.SET_REFERENCE_NULL,
      fieldName = "dependencyItem") // same as the `mappedBy` value above
  private DependentItem dependentItem;
}

@Entity
public class DependentItem {
  @OneToOne
  @JoinColumn(name = "dependent_dependency")
  private DependencyItem dependencyItem; // this is the `fieldName` to set
}
```

Real-world application: [Scenario.java](https://github.com/OpenAEV-Platform/openaev/blob/7e088a9fb0af3405676cc770ddd32a67dcbfc086/openaev-model/src/main/java/io/openaev/database/model/Scenario.java#L181-L187).

## Java beans

### Entity audit

Use Hibernate audit annotations to track creation and update times automatically:

- `@CreationTimestamp`
- `@UpdateTimestamp`

Hibernate does not update `updated_at` for relationship changes (many-to-many), so override the setters of linked objects:

```java
public abstract class AuditableEntity {

  // ...

  @CreationTimestamp
  @Column(name = "output_parser_created_at")
  @JsonProperty("output_parser_created_at")
  @NotNull
  private Instant createdAt;

  @UpdateTimestamp
  @Column(name = "output_parser_updated_at")
  @JsonProperty("output_parser_updated_at")
  @NotNull
  private Instant updatedAt;

  // ...

  // For linked objects, override setters:
  // Hibernate doesn't update updated_at for relationships (many-to-many)
  public void setTeams(List<Team> teams) {
    this.updatedAt = now();
    this.teams = teams;
  }
}
```

### Lombok for boilerplate reduction

Lombok is essential to keep code clean and concise. It generates common methods:

- Getters and setters (`@Getter`, `@Setter`)
- Constructors (`@NoArgsConstructor`, `@AllArgsConstructor`)
- `toString()`, `equals()` and `hashCode()` (`@ToString`, `@EqualsAndHashCode`)
- Builders (`@Builder`)

Example on a JPA entity:

```java
@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
public class User {
  @Id
  @Column(name = "user_id")
  private String id;

  @Column(name = "user_email")
  private String email;
}
```

DTOs stay immutable: use `@Value` and `@Builder`, never `@Setter` (see [DTOs](#dtos-data-transfer-objects)).

This avoids repetitive code, improves maintainability, and keeps entities and DTOs focused on their domain logic. See the [Lombok documentation](https://projectlombok.org/).

## Testing

### Structure

Name test methods with the **`given_X_should_Y`** pattern (see [Tests](backend-tests.md#given-this-then-that)), and structure the body with the **Arrange / Act / Assert (AAA)** pattern:

```java
@Test
void given_userWithoutRole_should_assignDefaultRoleOnSave() {
  // Arrange
  ...
  // Act
  ...
  // Assert
  ...
}
```

### Fixtures

- Create clear, reusable test fixtures.
- Store them in dedicated classes per domain/entity.
- Avoid test duplication and inline data.

### Composers

Use **composer builders** to simplify the creation of complex test objects:

```java
User user = UserComposer.defaultUser().withEmail("foo@bar.com").build();
```

## JavaDoc

Add JavaDoc to all **public service methods**. Be concise: focus on the *what* and *why*, not the *how*.

```java
/**
 * Finds a user by email (case-insensitive).
 *
 * @param email Email to search for
 * @return Matching user
 */
public User findByEmailIgnoreCase(String email) { ... }
```

## Migration numbering

### 1.x to 5.x (archived)

Consistent versioning scheme:

```text
V1_1
...
V1_99
V2_01
```

### 6.x

**Versioning**

Migration files are versioned with the scheme `6.<timestamp>`:

```text
6.20260721095242601
```

```text
openaev-api/src/main/java/io/openaev/migration/
├── V6_20260719120000000__Add_injector_contract_author.java
├── V6_20260719130000000__Fix_tanium_required_configurations.java
├── V6_20260720178453597__Remove_Argument_Subtype_And_Unwrap_Json.java
├── V6_20260720190000000__Add_expectation_expected_security_platforms.java
├── V6_20260720191000000__Add_payload_expected_security_platforms.java
└── V6_20260720192000000__Backfill_external_injector_contract_author.java
```

**Out-of-order migrations**

Some internal instances allow migrations to run out of order: developers do not need to rename a migration file so that it is strictly last in lexicographical order. A new migration will apply on these instances even if another developer has already committed a migration with a later timestamp.

**CI guard for releases**

A CI guard breaks the build when a migration file is named so that it would sort between two already released migrations. Migrations pending release can be added in any order, but once released they cannot be interleaved: all new migrations must sort after the released block for the guard to pass.

**Migration file tooling (Maven plugin)**

The plugin CLI must be run from the `openaev-api` module root directory.

1. Make sure the plugin is installed (from the repository root):

   ```bash
   mvn clean install -DskipTests=true
   ```

2. Run the migration command (from the `openaev-api` module root):

   ```bash
   cd openaev-api
   mvn openaev:migration -Dreason="Add more columns to table"
   ```

## Open questions (not yet decided)

- `@Autowired` on properties or on a constructor? Proposal: `@RequiredArgsConstructor` for everything that is not a POJO, with injected fields `private final`.
- `@Data`: avoid by preference. See the Lombok section; we could define when it may be used.
- `@Builder`.
- Add `@LogExecutionTime` to REST APIs.
- Limit on method parameters? None today, but 5 max would be a good norm.
- `MapConstruct` classes.
- Exceptions: limit/avoid the use of `RuntimeException`.
