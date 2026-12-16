# Admin group as a Danger Zone: Technical Design

**Issue**: https://github.com/OpenAEV-Platform/openaev/issues/9852

**PR**: https://github.com/OpenAEV-Platform/openaev/pull/10595

**Type**: Full Stack

**Estimation**: [ **M** ]

---

# 📋 Context

Any user who can manage groups can delete the built-in administrators group today. That group holds
full privileges and is the one that receives every marking by default. If it is deleted by mistake,
it has to be recreated by hand, and nothing guarantees it comes back as it was.

OpenCTI flags its admin group as a **Danger Zone** item that cannot be deleted. OpenAEV already has
the same concept and chip (`DangerZone`), shown on the default tenant, protected markings and
platform admin users. This design applies it to the administrators groups.

Two groups are concerned:

| | Platform group | Tenant group |
|---|---|---|
| Name | "Administrators" | "Admin" (one per tenant) |
| Created by | the startup bootstrap (`InitAdminCommandLineRunner`) | the starter pack (`V20260330_Default_tenant_data`), or the bootstrap for the default tenant |
| Id | fixed (`PLATFORM_ADMIN_ACCESS`) | derived from the tenant for the default tenant, random for the others |
| Role | platform admin role | tenant "Admin" role, with BYPASS |
| Markings | n/a | receives every marking of the tenant |

# ✅ Acceptance criteria

1. Both lists of groups (tenant settings and platform settings) show the Danger Zone chip next to the
   name of the administrators group, with the tooltip "This is the administrators group. It can be
   updated but cannot be deleted."
2. Its Delete action is disabled, with the same tooltip, in both group menus. Other groups are
   unchanged.
3. The API refuses its deletion: `400` with the message "The administrators group is protected
   (Danger Zone) and cannot be deleted". The UI cannot be bypassed.
4. On upgrade, every tenant's "Admin" group is flagged, found as in markings (see below). Only the
   flag changes: its markings, automatic assignment of new markings, roles and members are kept.
   Nothing is created, and the way the admin group is resolved elsewhere (startup, SSO) is unchanged.

## Decisions on the open points of the issue

| Open point | Decision |
|---|---|
| Members of a restored group | Out of scope: this PR restores nothing (see [Open problem](#-open-problem-next-chunk-not-in-this-pr)). |
| Name conflicts | Out of scope: the group is found exactly as the markings datapack finds it. |
| Editing | Only deletion is blocked. Renaming and changing roles, members and markings stay allowed. |

# 🏗️ Design

## Data model

`groups.group_protected BOOLEAN NOT NULL DEFAULT false`, mapped on `Group.protectedGroup`. It is set
by the backend only (the datapack through `TenantGroupService.protect`, and `PlatformGroupService`),
never read from an input.

Why a flag rather than a check on the id or the name:

- the tenant group of a non-default tenant has a random id;
- names are not unique and can be changed;
- the front needs a field to show the chip, and the delete check needs a cheap test.

## Migration and datapack

| Step | Kind | What it does |
|---|---|---|
| `V6_20261214100000000__Add_group_protected` | Flyway | Adds the column and flags the platform group by its fixed id (one row at most). |
| `V20261214_Protected_admin_group` | Datapack, once per tenant, also for tenants created later | Flags the tenant's "Admin" group, if there is one. |

The tenant group cannot be flagged in SQL: it has no fixed id. The datapack finds it the way
`V20261028_Groups_receiving_every_marking` finds the group that receives every marking:
`tenantGroupService.findByNameAndTenantId("Admin", tenantId)`. It is the same group: the one
seeded by the starter pack, with the BYPASS role, receiving every marking (`group_auto_new_marking`).
When found, `TenantGroupService.protect(tenantId, group)` sets the flag and nothing else. When not
found, nothing happens.

## Startup

- `PlatformGroupService.ensureInternalPlatformGroupWithRoles` keeps the platform group flagged.
- `AdminPrivilegeService` is unchanged: the startup resolution of the default tenant's admin group
  stays as it is. That group is the "Admin" group the datapack flags.

## Shared protection

Markings, tag rules and the default tenant were already protected, each with its own flag, delete
check, message and chip. Rather than adding a fourth copy, groups, markings and tag rules now share one
small piece (review of PR #10595).

```mermaid
classDiagram
    class Protectable {
        <<interface>>
        +isProtectedEntity() boolean
        +protectedEntityLabel() String
        +assertNotProtected(entity, action)$ void
    }
    class ProtectedEntityException
    class ActionRefusedException
    ActionRefusedException <|-- ProtectedEntityException
    Protectable ..> ProtectedEntityException : throws
    class Group
    class MarkingDefinition
    class TagRule
    Protectable <|.. Group
    Protectable <|.. MarkingDefinition
    Protectable <|.. TagRule
```

- **Back:** `io.openaev.database.model.Protectable` (openaev-model). Each implementer keeps its own
  column and API field (`group_protected`, `marking_definition_protected`, `tag_rule_protected`), so
  no migration and no API change for markings and tag rules. `Protectable.assertNotProtected(entity,
  action)` is the one check. It throws `ProtectedEntityException`, an `ActionRefusedException` that
  `RestBehavior` already answers with `400` and `{"message": ...}`. The message is
  `"<label> is protected (Danger Zone) and cannot be <action>"`.
- **Front:** `components/common/tag/nameWithDangerZone(name, isProtected, tooltip)` renders the name
  followed by the `DangerZone` chip. It is used by the groups (tenant and platform), markings, tenants
  and players lists.
- The default tenant keeps its own backend check: `Tenant` has no protection flag (only the default
  tenant id is protected), so it uses the shared front helper only.

| Entity | Action refused | Message | Status |
|---|---|---|---|
| Group | delete | The administrators group is protected (Danger Zone) and cannot be deleted | 400 (new) |
| Marking definition | delete | The marking definition TLP:RED is protected (Danger Zone) and cannot be deleted (was "Protected marking definitions cannot be deleted") | 400, unchanged |
| Marking definition | update | The marking definition TLP:RED is protected (Danger Zone) and cannot be updated (was "Protected marking definitions cannot be updated") | 400, unchanged |
| Tag rule | delete | The rule of the tag opencti is protected (Danger Zone) and cannot be deleted (was "Deletion of a rule of the tag opencti is not allowed") | **400, was 403** |

## Deletion

`Protectable.assertNotProtected(group, "deleted")` is the first check of `TenantGroupService.delete`
and `PlatformGroupService.delete`, the only two ways to delete a group (there is no bulk delete). It
runs before the privilege checks, so a caller allowed to delete groups gets the clear `400` rather than
a `403` caused by the group's BYPASS role.

## API

| Output | New field |
|---|---|
| `TenantGroupOutput` | `group_protected` |
| `PlatformGroupOutput` | `platform_group_protected` |

No new endpoint.

## Front

- `components/common/tag/nameWithDangerZone.ts`: the shared name-with-chip helper (see above).
- `groups/protectedGroupMessage.ts`: the tooltip of the administrators group.
- `tenantGroups.queryable.ts`, `platformGroups.queryable.ts`: the chip in the name column.
- `MarkingDefinitions.tsx`, `tenants.queryable.ts`, `Players.tsx`: their existing chip now goes
  through the shared helper.
- `fds-migration/migration-state.json`: tracks `GroupPopover.tsx`.
- `GroupPopover.tsx` (migrated from `.jsx`), `PlatformGroupPopover.tsx`: Delete disabled with the
  tooltip, as `TenantPopover` does for the default tenant.
- `en.json` and the 8 other language files: the new tooltip.

# 🧪 Tests

| Area | Test |
|---|---|
| Datapack | protects the "Admin" group and keeps its markings, automatic assignment and members; creates no group when there is no "Admin" group; leaves another group unprotected |
| API | `TenantGroupApiTest`, `PlatformGroupApiTest`: the flag is read, delete returns `400` and the group remains |
| Startup | `InitAdminCommandLineRunnerTest`: the platform group is protected |
| Shared check | `ProtectableTest`: message and refusal for each implementer, nothing refused when not protected |
| Markings, tag rules | `MarkingDefinitionApiTest`: deleting a protected definition returns `400` with the message; `TagRuleServiceTest`: a reserved rule is refused with `ProtectedEntityException` |
| Front | `nameWithDangerZone` renders the chip only when protected; Delete disabled only on a protected group, in both menus |

# ⚠️ Risks

- A tenant whose "Admin" group was deleted or renamed before this version gets no protected group
  (see the open problem below).
- The datapack keeps the single-result lookup of the markings datapack: like it, it expects at most
  one group named "Admin" per tenant.

# 🔓 Open problem (next chunk, not in this PR)

Instances where the "Admin" group was already deleted or renamed before this version end up with no
protected administrators group. Restoring or recreating it (which name, which role, which members,
what to do with a customer group of the same name) is left for a later chunk; this PR does nothing
there.
