# Tests : Load, Architecture, Integration …

> Source: [Notion — Tests : Load, Architecture, Integration …](https://app.notion.com/p/1c48fce17f2a80779c87ec1bbd460cd3) · Area: Back-end · Status: Mandatory

## Load testing

- [Goose](https://docs.rs/goose/latest/goose/)
- [Locust](https://locust.io/)

## End-to-end (E2E)

- [Playwright](https://playwright.dev/)

## Architecture

- [ArchUnit introduction](https://www.baeldung.com/java-archunit-intro)

## Integration

### Group tests

Use the `@Nested` and `@DisplayName` annotations to group and describe test cases. See the `ExerciseApiSearchTest` class for reference.

### Transactional class

Mark the test class `@Transactional` whenever the tests persist objects in the database. Tests then don't clash with each other because of static data, and all data is rolled back after each test method.

```java
@Transactional
@TestInstance(PER_CLASS)
public class MyTestClass extends IntegrationTest {}
```

### Given this, then that

Name test methods with the "Given this, then that" pattern: `given_X_should_Y`.

Structure the test body with the **Arrange / Act / Assert (AAA)** pattern, one `// Arrange`, `// Act` and `// Assert` comment per block.

```java
@DisplayName("Given existing assetGroup, should delete assetGroup successfully")
@Test
@WithMockAdminUser
void given_existingAssetGroup_should_deleteAssetGroupSuccessfully() {
  // Arrange
  ...
  // Act
  ...
  // Assert
  ...
}
```

## Unit testing

### JSON asserts

The [JsonUnit](https://github.com/lukas-krecan/JsonUnit) library is available in `openaev-api`. Use it to make JSON asserts easier to read and to avoid parsing code in tests.

The library works best with string representations of JSON, both for the actual and the expected values.

- Introduction: [JsonUnit with AssertJ](https://www.baeldung.com/jsonunit-assertj-json-unit-test)
- Example in the codebase: [`ExerciseApiExportTest.java`](https://github.com/OpenBAS-Platform/openbas/blob/7a5e499e7318d2a6ce73583fd165bf3050bac13a/openbas-api/src/test/java/io/openbas/rest/exercise/ExerciseApiExportTest.java#L384)

## Manual testing

For important features, follow the "[OpenBAS] Manual Testing of important features" checklist below.

### Authentication

#### User/password

Log in as an admin user:

| Step | Action | Expected result |
| --- | --- | --- |
| 1 | Log in with user/password | Connected to the admin section |

Log in as a player user:

| Step | Action | Expected result |
| --- | --- | --- |
| 1 | Log in with user/password | Connected to the player section |

#### GitHub provider

No steps defined yet.

#### Microsoft provider

No steps defined yet.

### Data management

Persons:

| Step | Action | Expected result |
| --- | --- | --- |
| 1 | Create a new player | A new player is created |
| 2 | Update this new player with a phone number | The new player is updated |
| 3 | Create a new team | A new team is created |
| 4 | Add the player to this team | The new team has a member |

Medias:

| Step | Action | Expected result |
| --- | --- | --- |
| 1 | Create a new channel | A new channel is created |

Challenge:

| Step | Action | Expected result |
| --- | --- | --- |
| 1 | Create a new challenge with a flag | A new challenge is created |

### Create and launch an exercise

| Step | Action | Expected result |
| --- | --- | --- |
| 1 | Create a new exercise | A new exercise is created |
| 2 | Add teams to this exercise and enable users | Teams added |
| 3 | Add variables to this exercise | Variables added |
| 4 | Add a mail inject: target a team; fill in the content using variables | Mail inject added |
| 5 | Add an SMS inject: target a team; fill in the content using variables | SMS inject added |
| 6 | Add a challenge inject: target a team; publish a challenge | Challenge inject added; the challenge is shown in Definition > Challenges |
| 7 | Add a channel inject: target a team; publish a challenge | Channel inject added |
| 8 | Launch the exercise | All injects run correctly. Players receive the email and SMS. Players can access challenges and medias. |
| 9 | Open a challenge in anonymous mode | The challenge is displayed |

## Deploying development branches

GitHub Actions deploys development branches to a URL built from the branch name, truncated to 20 characters.
