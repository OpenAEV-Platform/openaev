# Deprecation Strategy

> Source: [Notion — [DRAFT] Deprecation Strategy](https://app.notion.com/p/1138fce17f2a80a3a04bd330f2e79202) · Area: Back-end · Status: Draft

The REST API and the Python client API must be considered products in their own right. Breaking them requires:

1. good reasons,
2. proper communication,
3. a deprecation period (before actually breaking) and tools/docs to help migrations.

## Our deprecation strategy

### Publicize

API breaking changes must always be challenged within the team: reach out to senior developers and staff engineers to discuss them, and log the decision properly in your brainstorm document.

### Deprecate, then break

When a breaking change is necessary, keep the old feature working for a fixed period with a deprecation marking/warning, then remove the old code.

> Deprecated API methods and attributes are maintained for **3 months**.

For instance, a deprecation introduced in 1.7.x must be removed 3 months later, in a major release.

> Rollback must be possible in our migration scripts.

### Communicate

Internally, developers must ensure that:

- the brainstorm document clearly states the breaking changes introduced;
- breaking changes are logged in the brainstorm document with validation from both Product and Tech.

Externally:

- Developers update the public documentation if impacted.
- Developers add a migration guide to the public documentation, covering:
  - all breaking changes for the version;
  - how to migrate old code, if possible;
  - when the old API will be decommissioned.
- The Product team prepares the communication that accompanies the release of the breaking changes (Slack message, GitHub release note, possibly a blog post, etc.), referencing the migration guide and other resources.

Communication must cover both:

1. the API deprecation, at version X.X.X;
2. the API removal, at version Y.Y.Y.

## Cookbook

> This section lists the use cases encountered so far and how they were solved. It is a work in progress and will grow as more cases are handled.

### Changes to an endpoint URI

**Proposal**

- All the logic lives in the new endpoint; the old endpoint calls the new one.
- The old endpoint has the `@Deprecated` annotation.
- The old endpoint has Swagger documentation stating when it will be removed.

```java
@Operation( // Swagger documentation
    summary = "Retrieved injects for an exercise",
    deprecated = true,
    description = "This endpoint has been deprecated since version X and will be removed 3 months from DATE"
)
@ApiResponses(value = {
    @ApiResponse(
        responseCode = "200", description = "Retrieved injects for an exercise",
        content = {
            @Content(mediaType = "application/json", schema = @Schema(implementation = InjectOutput.class))
        }
    ),
})
@GetMapping(EXERCISE_URI + "/{exerciseId}/injects/simple")
@PreAuthorize("isExerciseObserver(#exerciseId)")
@Transactional(readOnly = true)
@Deprecated(since = "XX/XX/XXXX") // for internal developers
public Iterable<InjectOutput> exerciseInjectsSimple(@PathVariable @NotBlank final String exerciseId) {
    return this.injectService.injects(InjectSpecification.fromExercise(exerciseId));
}
```

- The old endpoint stays next to the new one, in the same `api/{feature}` package (see [Package Structure](backend-package-structure.md)). Do not create a separate package for deprecated endpoints: `@Deprecated` and the removal date in the Swagger documentation are enough to find and remove it.

```text
src/main/java/io/openaev/api
└── exercise
    └── ExerciseInjectApi.java   # new endpoint + @Deprecated old endpoint calling it
```

### Changes to the model

**Proposal**

_Not defined yet._
