# RESTful API

> Source: [Notion — RESTful API](https://app.notion.com/p/1c48fce17f2a800f8da1fd92e02f8148) · Area: Back-end · Status: Mandatory

## URI naming rules

- Use **lowercase only** in all URI paths.
- Use **hyphens (`-`)** to separate words, for readability.
- Avoid **underscores (`_`)** and camelCase in base paths.
- Underscores or camelCase are allowed in **query parameters only**.

```java
public static final String PLAYER_URI = "/api/players";
```

## Use nouns, not verbs (no actions)

The HTTP method already defines the action, so the endpoint path represents the resource (a noun):

| HTTP method | Purpose | Example |
| --- | --- | --- |
| `GET` | Retrieve data | `/articles/` |
| `POST` | Create new data | `/articles/` |
| `PUT` | Update existing data | `/articles/:id` |
| `DELETE` | Remove data | `/articles/:id` |

> `GET /users/42` is preferred over `GET /getUserById/42`.

## Logical nesting of endpoints

Reflect object relationships in the endpoint structure:

```text
GET /articles/:articleId/comments
```

Here, `comments` are logically nested under `articles`.

## Swagger annotations

Always annotate REST endpoints with Swagger to document their usage and expected behaviour.

```java
@Operation(
    summary = "Retrieve the latest exercise by external reference ID (example: a report ID")
@ApiResponses(
    value = {
      @ApiResponse(
          responseCode = "200",
          description = "Found the exercise",
          content = {
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ExerciseSimple.class))
          }),
      @ApiResponse(responseCode = "404", description = "Exercise not found", content = @Content)
    })
@LogExecutionTime
@GetMapping(OPENCTI_URI + "/exercises/latest/{externalReferenceId}")
public ExerciseSimple latestExerciseByExternalReference(
    @PathVariable @NotBlank final String externalReferenceId) {
  return scenarioService.latestExerciseByExternalReference(externalReferenceId);
}
```

## Sources

- [Best practices for REST API design (Stack Overflow blog)](https://stackoverflow.blog/2020/03/02/best-practices-for-rest-api-design/)
- [API naming conventions (api.gov.au)](https://api.gov.au/sections/naming-conventions.html)

## Open items (not yet decided)

- Add `@Deprecated` to endpoints whose format is inconsistent (e.g. `xx_xx`), following the [Deprecation Strategy](backend-deprecation-strategy.md).
- Consider using `ResponseEntity`.
- Consider verb-based service method names, e.g. `scenarioService.findAssetById` rather than `scenarioService.assetgroupsbyId`.
