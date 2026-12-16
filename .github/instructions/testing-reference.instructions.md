---
applyTo: "**/*Test*.java,**/test/**,**/*.test.*,**/*.spec.*,**/tests_e2e/**"
excludeAgent: "code-review"
description: "Background for coding agents: test tenant membership, unscoped-read and write-attribution detectors"
---

# Testing Reference

## Mock user and tenants

`@WithMockUser` does not put the mock user in `users_tenants`. When the test already grants a tenant
(`TenantIsolationTestHelper`, `tenantRepository.addUserToTenant(...)`), nothing else is needed. Turned on at class
level, `autoJoinDefaultTenant` makes a one-tenant caller a two-tenant caller: it trips the "tenant scope already
set for this transaction" guard and defeats the tests that expect a 400 on a missing tenant selector.

## Tenant isolation tests

Steps: `.claude/skills/add-test/TENANT_ISOLATION.md`.

## Unscoped reads and wrong-tenant writes

Every API shard of the pull request CI runs with `-Dopenaev.failclosed.detector=on
-Dopenaev.writeattr.detector=on`: a test fails when production code reads an active tenant table with
an empty scope (zero rows in production), or writes a `tenant_id` outside the request or job scope.
The failure names the site, its tables and the thread that ran the statement. Clear it in this order:

- Scope the test: seed fixtures inside `TenantScopedTransaction` with their tenant, and give the caller
  a membership (`TenantIsolationTestHelper`).
- `@ExpectsEmptyScopeReads("reason")` (`io.openaev.config`) only on a test whose subject is the empty
  answer of a caller or a path with no scope: it turns the fail-closed gate off for the whole test.
- `@WaivesUnscopedReads(value = "reason", reads = {"io.openaev.Foo.bar tables=t1,t2"})` on a test that
  asserts a positive outcome and cannot avoid the reads it names (a member of no tenant, a route that
  names no tenant). It waives those sites, for those tables, for that test only; an entry without
  `tables=` is refused.
- Each test carrying either annotation has its line in `test-scoped-read-waivers.txt`, whose size
  `TestScopedReadWaiversArchTest` freezes: a new annotation adds a line and raises `SIZE`.
- `failclosed-baseline.txt` and `writeattr-baseline.txt` waive a site for every test: the last resort,
  for a production read or write that is safe by design, with a comment giving the reason and the test
  that pins it.

`DetectorFlagsCanaryExtension` fails every test class of a CI run whose JVM lacks either flag. A shard
also fails when the write-attribution trigger cannot be installed or a statement's warnings cannot be
read: the test during which it happens fails, and the CI step fails on a non-zero count in
`writeattr-instrumentation-failures.txt`. A detector test that forces such a failure removes it with
`WriteAttrDetectorRecorder.discardInstrumentationFailures` once it has asserted it.
