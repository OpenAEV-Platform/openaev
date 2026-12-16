---
applyTo: "**/*Test*.java,**/test/**,**/*.test.*,**/*.spec.*,**/tests_e2e/**"
description: "Testing conventions: integration tests, unit tests, fixtures, composers, assertions"
---

# Testing Conventions

## How Many Tests

- **The fewest tests that cover all the new code**: one integration test per flow, parameterized tests
  for the list of refusal or error cases
- No test that restates configuration (one test per enum value, per mapping entry)
- Test through the public API: no direct test of a private method, of framework behaviour (Spring Security
  config, Hibernate internals) or of exact error wording (assert the status and error structure)
- Delete the tests of removed code in the same PR
- A new test fails when the code it covers is removed: run it once without the change. An assertion that an earlier check, a mock or the setup already answers proves nothing

## Integration Tests (API)

- Extend `IntegrationTest`
- `@TestInstance(PER_CLASS) @Transactional` on the class
- `@WithMockUser` → `io.openaev.utils.mockUser.WithMockUser` (NOT `org.springframework`)
- Group with `@Nested` + `@DisplayName`
- **Method naming**: `given_X_should_Y` → e.g. `given_validInput_should_createGroup()`, `given_crowdstrike_should_not_LaunchAtomicTesting()`
- **AAA pattern**: `// Arrange` / `// Act` / `// Assert`
- JSON: `assertThatJson(response).node("field").isEqualTo(...)` (json-unit library)
- URI constant at class level: `public static final String FEATURE_URI = "/api/..."`
- **Public endpoints** (`@AccessControl(skipRBAC = true)`): test WITHOUT `@WithMockUser` to verify unauthenticated access works
- **Constant sharing**: reuse constants from the controller via package-private `static final` + `static import` in the test — never duplicate literal values between source and test
- `@WithMockUser` gives no tenant membership. A test that writes through a tenant selector and grants no tenant
  of its own uses `@WithMockUser(autoJoinDefaultTenant = true)` on that method only, never on the class.

### Examples

```java
// Wrong: no AAA sections
Tag tag = tagComposer.forTag(TagFixture.getTagWithText("blue")).persist().get();
mvc.perform(delete(TAG_URI + "/" + tag.getId())).andExpect(status().isNoContent());

// Right
// Arrange
Tag tag = tagComposer.forTag(TagFixture.getTagWithText("blue")).persist().get();
// Act
ResultActions result = mvc.perform(delete(TAG_URI + "/" + tag.getId()));
// Assert
result.andExpect(status().isNoContent());
```

```java
// Wrong: literal copied from the source
.header("X-Chat-Client-Id", id)
// Right: constant imported from the source class (XtmOneClient)
.header(CHAT_CLIENT_ID_HEADER, id)
```

```java
// Wrong: asserts the message wording
assertThat(trace.getMessage()).isEqualTo("Agent busy");
// Right: asserts the status or error code
assertThat(trace.getStatus()).isEqualTo(BUSY);
```

### Unscoped Reads and Wrong-Tenant Writes

- CI fails a test whose code reads an active tenant table with an empty scope or writes a `tenant_id` outside its
  scope. Fix the test scope first (fixtures in `TenantScopedTransaction`, membership via `TenantIsolationTestHelper`).
- `@ExpectsEmptyScopeReads("reason")` only on a test whose subject is the empty answer (it turns the gate off for
  the whole test); `@WaivesUnscopedReads` only on a positive-outcome test that cannot avoid the reads it names, each
  with `tables=`. Either annotation adds its line to `test-scoped-read-waivers.txt`.
- `failclosed-baseline.txt` / `writeattr-baseline.txt` are the last resort, for a production site safe by design,
  with a comment giving the reason and the test that pins it.

## Integration Tests (Service)

- Extend `IntegrationTest` (same base as API tests)
- `@TestInstance(PER_CLASS) @Transactional` on the class
- `@WithMockUser` → `io.openaev.utils.mockUser.WithMockUser` (NOT `org.springframework`)
- `@Autowired` for the service under test and repositories
- Use **Fixtures** (`ExerciseFixture`, `InjectFixture`, `ScenarioFixture`, …) and **repositories** to set up real data
- Group with `@Nested` + `@DisplayName`
- Same `given_X_should_Y` naming and AAA pattern
- Prefer integration tests over unit tests for services that interact with the database

## Unit Tests (Service)

- Use only when the service has **no database interaction** (pure logic)
- `@ExtendWith(MockitoExtension.class)`
- `@Mock` for dependencies, `@InjectMocks` for the service under test
- Same `given_X_should_Y` naming and AAA pattern

## Fixtures

- Dedicated class per entity: `{Entity}Fixture`
- `createDefault{Entity}()` for unique names
- No inline data, no test duplication

## Composers

- `@Component`, extends `ComposerBase<{Entity}>`
- Call `.reset()` in `@BeforeEach`

## Dual-Scope Entity Tests

For entities with nullable `tenant_id` (Settings, User, Role, Group):

- **Isolation test**: create a platform entity (`tenant_id = null`) and a tenant entity (`tenant_id = X`); the platform service (e.g. `PlatformSettingsService`) lists only platform entries, the tenant service (e.g. `TenantSettingsService`) only that tenant's entries
- **Cross-tenant test**: create entities in tenant A and tenant B; the tenant service for tenant A never returns tenant B data
- **Create scope test**: the platform service always creates with `tenant = null`; the tenant service always sets a non-null tenant
- Test both APIs independently with appropriate `@WithMockUser` capabilities

## Frontend Tests (Vitest)

- **File location**: `openaev-front/src/__tests__/`, mirroring the source tree structure (e.g. source `src/utils/foo.ts` → test `src/__tests__/utils/foo.test.ts`)
- **File naming**: test file name must match the casing and format of the source file it tests (e.g. `url-helper.ts` → `url-helper.test.ts`, `Cron.ts` → `Cron.test.tsx`)
- Use `describe`, `expect`, `it` from `vitest`; use `vi` for mocks/spies
- Group related tests with nested `describe` blocks
- Use `describe.each` for parameterised tests over similar inputs
- **AAA pattern**: Arrange / Act / Assert (same as backend)
- Clean up shared state in `beforeEach` / `afterEach` (e.g. `localStorage.clear()`). `vi.restoreAllMocks()` restores `vi.spyOn` spies only: clear or reset every shared `vi.fn()` yourself, or an assertion can pass on the previous test's calls

### Design system components in unit tests

- A component rendering a library `Tooltip` must be wrapped in `<TooltipProvider>` (from `@filigran/design-system`) in the test — the app mounts it once in `index.tsx`
- Assert design-system adoption with the helpers of `src/__tests__/utils/designSystemAssertions.tsx`: `expectLibraryStyled` / `expectLibraryButton` / `expectLibraryIconButton` / `expectLibrarySearchField` (carries the library's state classes) and `expectNoMuiControls` (no `Mui*-` class except icon glyphs). Run them on a real subtree — a guard over mocked-out children asserts nothing, so also assert the subtree rendered something
- Accessibility via `@testing-library/jest-dom`: `toHaveAccessibleName` / `toHaveAccessibleDescription`, never `textContent` (it cannot tell "in the DOM" from "announced", e.g. inside an `aria-hidden` icon slot)
- jsdom does not apply the library stylesheet: assert **structure** (slots, classes, attributes), never computed style. Pixel values are measured in a real browser
- Library `TabsTrigger` activates on pointer down: fire `mouseDown`, not `click`

## Frontend E2E Tests (Playwright)

- Playwright for E2E: `yarn test:e2e`
- E2E config: `tests_e2e/`, fixtures in `tests_e2e/fixtures/`
- Locate by role and accessible name (`getByRole(..., { name, exact: true })` — the name match is a substring otherwise), not by `Mui*` classes: library fields have a different DOM. Field errors go through `MuiFormHelpers.getFieldError` (`tests_e2e/utils/MuiFormHelpers.ts`), which handles both MUI and library shapes
- E2E is the only gate that sees some regressions (e.g. a `<button>` that became a submit inside a form) — run the relevant specs when converting interactive components
- Import `test` from `tests_e2e/fixtures` (enforced by lint) and pick the user with `test.use({ persona })`. It defaults to admin; use `manager` or `observer` to verify permission rules (personas in `tests_e2e/utils/personas.ts`)
