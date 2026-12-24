# Bulk snapshot export

The bulk snapshot export is a pair of REST API endpoints that return the current, verified state of
every Asset in a Tenant, one page at a time. It is built for the OpenGRC connector and other GRC
(Governance, Risk and Compliance) integrations: instead of replaying every Simulation, the consumer
polls these endpoints and syncs only what changed.

> [!NOTE]
> **Preview feature**
>
> The bulk snapshot export is a preview feature, behind the `BULK_SNAPSHOT_EXPORT` flag, off by default.

## Enable the feature

Add `BULK_SNAPSHOT_EXPORT` to the `openaev.enabled-dev-features` property (empty by default), then
restart the platform:

```properties
openaev.enabled-dev-features=BULK_SNAPSHOT_EXPORT
```

The value is a comma-separated list of preview feature names. If the property already has a value,
extend it. The `Access observation snapshots` capability only appears in roles once the feature is
enabled.

## Create the connector account

Create a dedicated, non-administrator user for the connector and grant it the
`Access observation snapshots` capability. The connector authenticates with that user's API key. See
[Users and RBAC](https://filigran.io/docs/openaev/concepts/access/).

> [!WARNING]
> **Decide what the account sees**
>
> Observations follow the access rules of their Scenario and Simulation, and what the account sees
> depends on the `MARKING` preview feature (see
> [Enable the feature](#enable-the-feature) for how to set a flag).
>
> **`MARKING` off (default)**
>
> - an administrator, or an account with `Bypass` or `Access assessment`, sees the observations
>   of **every** Scenario and Simulation of the Tenant;
> - any other account only sees the observations of the Scenarios and Simulations it has a grant
>   on, plus the observations that belong to no Scenario or Simulation. Without any grant, the
>   stream only contains those parentless observations.
>
> **`MARKING` on**
>
> - an administrator, or an account with `Bypass`, sees every observation of the Tenant;
> - any other account needs the `Access observation snapshots` capability, and sees the
>   observations of the Scenarios and Simulations it has a grant on (or all of them with
>   `Access assessment`);
> - observations that belong to no Scenario or Simulation (the Simulation was deleted, or they come
>   from an atomic testing) are **hidden** from accounts without `Bypass`, so a grant-only account
>   can receive fewer observations than with the flag off;
> - observations about an Asset carrying markings are hidden unless the account holds **all** of
>   that Asset's markings, and the Asset is also removed from the Asset and security platform
>   references of the observations that stay visible. Give the connector account the markings of
>   every Asset it must export, otherwise the inventory is silently incomplete.
>
> In both modes a missing grant or clearance returns fewer results, never an error. Grant
> `Access observation snapshots` only to accounts meant to see this data.

## Endpoints

```http
POST /api/tenants/{tenantId}/snapshot/attack-observations/search
POST /api/tenants/{tenantId}/snapshot/vulnerability-observations/search
```

The request and response fields are described in Swagger UI, under **Snapshot API**.

The vulnerability observation stream carries two kinds of Findings, told apart by `finding_type`:
`CVE` (a known vulnerability) and `Weakness` (a weakness that is not a CVE, such as a weak
certificate or a weak configuration, reported by any Injector). `injector_type` names the type of
the Injector whose Inject reported the Finding, and is null for a Finding with no Inject.

## What's next?

- [REST API](rest-api.md) -- Authentication and Swagger UI
- [Users and RBAC](https://filigran.io/docs/openaev/concepts/access/) -- Create the connector account and role
- [Configuration](https://filigran.io/docs/reference/openaev/configuration/) -- Set platform properties
