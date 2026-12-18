---
name: review-security
description: >-
  Security review checklist for OpenAEV code: RBAC, tenant isolation, data exposure,
  authentication. Use when reviewing PRs or auditing security of a feature.
---

# Security Review

## Procedure

### Step 1 — Check @AccessControl coverage

- Every REST endpoint MUST have `@AccessControl`
- Verify `resourceType` matches the entity being accessed
- Verify `actionPerformed` matches the HTTP method semantics
- If `skipRBAC = true` is used, verify there's a comment explaining why

### Step 2 — Check tenant isolation

- No entity declares a Hibernate `@Filter`: a tenant table is scoped by the statement inspector, and `TenantFilterRemovedArchTest` fails the build on a filter
- An entrypoint that reaches a gated tenant table declares a `TxCtx`: [multi-tenancy › Read Isolation](../../../.github/instructions/multi-tenancy.instructions.md#read-isolation-the-statement-inspector)
- Search for any native `@Query`:
  ```bash
  grep -rn "nativeQuery = true" openaev-model/ openaev-api/
  ```
- Each one follows [multi-tenancy › Critical Rules](../../../.github/instructions/multi-tenancy.instructions.md#critical-rules) 1 and 2
- Tenant relation must be `@JsonIgnore` — never in API output

### Step 3 — Check data exposure

- New controllers must use Output DTOs — never return JPA entities directly
- Swagger annotations must be explicit for LAZY relations:
  `@ArraySchema(schema = @Schema(type = "string"))` when returning IDs
- No `tenant_id` in any JSON response
- No stack traces or internal error details exposed to clients

### Step 4 — Check authentication & authorization

- Protected endpoints require valid session (Spring Security)
- Admin-only operations: `ResourceType.UNKNOWN` or explicit admin check
- Tenant capability or grant decisions go through `PermissionService`: [security › Permission Decisions](../../../.github/instructions/security.instructions.md#permission-decisions)
- Grant-managed resources: verify they're in `RESOURCES_MANAGED_BY_GRANTS`
- `isUserHasAccess()` returns meaningful logic, not just `return true`

### Step 5 — Check secrets & credentials

```bash
grep -rn "password\|secret\|api_key\|apiKey\|token" --include="*.java" --include="*.ts" src/
```

- No hardcoded credentials
- Secrets in `application.properties` use environment variables
- No `.env` files committed

### Step 6 — Report

Document findings using conventional comments format:
- `issue (blocking):` for security vulnerabilities
- `suggestion (non-blocking):` for improvements
- `note:` for informational items

