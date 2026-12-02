# Tenant of the non-prefixed API routes

!!! info ""

    * **Introduced in**: `OpenAEV [MigrationVersion]`

## Description of changes

The non-prefixed API routes (`/api/...`, without `/api/tenants/{tenantId}`) read the tenants of the request scope: the tenants named in the `X-Tenant-Ids` header, or every tenant of the caller when the header is absent. The endpoints below read the default tenant on these routes, whatever the header said. They now follow the request scope:

| Endpoint | With `X-Tenant-Ids: B` | Without the header |
|:--|:--|:--|
| `GET /api/findings/{id}`, `GET /api/findings/{id}/summary` | finding of B; summary counted in the tenant of the finding | finding of any tenant of the caller |
| `GET /api/sessions`, `GET /api/sessions/user/{userId}`, `DELETE /api/sessions/{sessionId}`, `DELETE /api/sessions/user/{userId}` | users of B | users of every tenant of the caller |
| `PUT /api/me/profile` with an organization | organization of B, also the `user_organization` of the response; `400` when the header names several tenants | the single tenant of the caller; `400` for a caller of several tenants |
| `GET /api/me` | the user described in B: capabilities, grants, groups and organization of B; the default tenant when the header names several tenants | the user described in the default tenant |
| `PUT /api/me/profile` without an organization | clears the organization of B; clears none when the header names several tenants | clears the organization of the caller's tenant when the caller has one tenant |
| `POST /api/mappers/store/{importId}` (dry run) | mapper built in B; `400` when the header names several tenants | the single tenant of the caller; for a caller of several tenants, the default tenant when the caller belongs to it, `400` otherwise |
| Tenant role create, update and delete | reserved role ids checked in the role's tenant | same |
| `GET /api/bulk-operations` and the bulk operation stream events | operations of B, plus the caller's operations that carry no tenant | operations of every tenant of the caller, plus the caller's operations that carry no tenant |
| `GET /api/collectors/{type}/image`, `GET /api/collectors/id/{collectorId}/image`, `GET /api/injectors/{type}/image`, `GET /api/images/executors/icons/{type}`, `GET /api/images/executors/banners/{type}` | image of B, or the default tenant's image of that type when B has none; `400` when the header names several tenants | image of the caller's single tenant; for a caller of several tenants, the default tenant when the caller belongs to it, `400` otherwise |
| `GET /api/images/security_platforms/id/{id}/{theme}`, `GET /api/images/channels/id/{id}/{theme}` for a security platform or channel without a logo | fake detector icon of the tenant of the security platform or channel | same |
| `GET /api/injects/expectations` and its polls `/{sourceId}`, `/assets/{sourceId}`, `/prevention`, `/prevention/{sourceId}`, `/detection`, `/detection/{sourceId}`, `/ai/{sourceId}` | expectations of B; `400` when the header names several tenants | expectations of the single tenant of the caller; for a caller of several tenants, the default tenant when the caller belongs to it, `400` otherwise |
| `GET /api/injects/expectations/logging/{sourceId}` | an empty list while the Logging expectation feature is disabled, whatever the tenants; with the feature enabled, the same as the other polls | same |
| `GET /api/endpoints/{endpointId}`, `PUT /api/endpoints/{endpointId}` | endpoint of B, or of any tenant the header names; tags and linked user checked in the tenant of the endpoint | endpoint of the single tenant of the caller; for a caller of several tenants, the default tenant when the caller belongs to it, `400` otherwise |
| `GET /api/agent/installer/openaev/token`, `GET /api/agent/installer/openaev/{platform}/{installationMode}` | token and install command of B; `400` when the header names several tenants | token and install command of the single tenant of the caller; for a caller of several tenants, the default tenant when the caller belongs to it, `400` otherwise |

The write routes below name one tenant on the non-prefixed route. Each one acts on rows that carry no tenant of their own, found through a parent (a simulation, a scenario, a lessons template, an inject, a challenge, a mapper, a payload) that carries one:

| Family | Endpoints (non-prefixed) |
|:--|:--|
| Objectives and evaluations | create, update and delete of an objective and of an evaluation, on a simulation and on a scenario |
| Lessons | categories, questions, teams, apply a template, empty, reset answers, on a simulation and on a scenario |
| Lessons templates | create, update and delete of a category, of a question, and delete of a template |
| Logs | create, update and delete of a simulation log |
| Articles | create, update and delete, on a simulation and on a scenario |
| Variables | create, update and delete, on a simulation and on a scenario |
| Comchecks | `POST` and `DELETE` of a communication check of a simulation |
| Expectations | `PUT /api/expectations/{id}`, `PUT /api/expectations/{id}/{sourceId}/delete`, and the collector update `PUT /api/injects/expectations/{id}` and bulk update `PUT /api/injects/expectations/bulk` |
| Challenge validation | `POST` of the answer of a player to a challenge of a simulation |
| Duplicate and import | duplicate of a simulation and of a scenario, import of injects into a simulation and into a scenario |
| Challenges | update and delete of a challenge |
| Mappers, dashboards, detection remediation | update, delete and duplicate of an import mapper, update of a custom dashboard, rule generation for an inject and a security platform |

| Caller | Without the header | With a header naming several tenants |
|:--|:--|:--|
| Belongs to one tenant | acts in that tenant | `403`: the header names a tenant the caller does not belong to |
| Belongs to several tenants, the default one among them | acts in the default tenant: a parent of another tenant answers `404`, and the right is checked in the default tenant | `400` with `TENANT_SINGLE_SCOPE_REQUIRED` when every tenant the header names is one of the caller's, `403` otherwise |
| Belongs to several tenants, not the default one | `400` with `TENANT_SELECTOR_REQUIRED` | `400` with `TENANT_SINGLE_SCOPE_REQUIRED` when every tenant the header names is one of the caller's, `403` otherwise |

A child row named in the path is found through its parent: a category, a question or an expectation of another tenant answers `404`, even when its id is named under a parent of the request's tenant. A bulk update of expectations answers `404` when none of its ids belongs to an inject of the request's tenant.

The access check of every endpoint on these routes reads the caller's rights, capabilities and grants in the tenants of the request scope, and requires them in each of those tenants. It does not check the default tenant on top of them:

| Caller | With `X-Tenant-Ids: B` | Without the header |
|:--|:--|:--|
| Holds the right in B only | allowed, as on `/api/tenants/B/...` | allowed when B is its only tenant; `403` with `TENANT_SCOPE_FORBIDDEN` when it also belongs to another tenant where it lacks the right |
| Holds the right in the default tenant only | `403` | `403` with `TENANT_SCOPE_FORBIDDEN` when it also belongs to B |
| Holds the right in A and in B, header `A,B` | allowed | allowed when A and B are its only tenants |
| Belongs to no tenant | `403`: a header names only tenants the caller belongs to | reads no tenant row: `400` with `TENANT_MEMBERSHIP_REQUIRED` on the user reads (`GET /api/users`, `/api/users/{id}`, `/api/users/find`, `/api/users/search`), `404` on a Scenario, Simulation, Inject or custom Dashboard read by id |

Without the header, the scope is every tenant of the caller, or the default tenant on an endpoint that needs a single tenant. A refusal in every tenant of the scope answers a plain `403`; `TENANT_SCOPE_FORBIDDEN` marks a scope where the right holds in some tenants and not in others. The body of a refusal follows the scope alone: a header naming one tenant where the right is missing answers a plain `403`, whichever tenant that is.

A header names only tenants the caller belongs to, and a header naming another tenant answers `403`. So the right held in B only opens the non-prefixed route with `X-Tenant-Ids: B` to a member of B, exactly as the prefixed route `/api/tenants/B/...` does.

A caller that belongs to no tenant has a scope that names no tenant on the non-prefixed route: its access check counts its platform rights and its administrator flag, not the rights of its groups in a tenant, and its reads find no row of any tenant. The graph routes exist on the prefixed route only, where a tenant the caller does not belong to answers `403`.

The audit document of a request carries a `tenant_id`: the one tenant the request works in, from its path or its `X-Tenant-Ids` header. It is null for a login, a logout, a session expiry, a request whose scope holds several tenants, and an endpoint that opens no transaction. A log shipper rule that routes audit documents on the default tenant does not match those documents.

On the non-prefixed route, the full text search reads the tenants of the request scope, with the caller's rights in each of them: a tenant where the caller lacks the right for a class contributes no result of that class. A caller that belongs to no tenant gets no result.

The connector lists (`GET /api/injectors`, `/api/collectors` and `/api/executors`) read the instance state of each connector in every tenant of the request scope.

A bulk operation launched over several tenants carries no tenant: its launcher sees it on every route and every stream, and no other user sees it.

On the non-prefixed routes, these image responses carry `Cache-Control: no-store`: the same URL serves the image of the tenant the caller selects, so a browser or a shared cache must not store it. On the tenant-prefixed routes, which name the tenant in the URL, the connector images are cacheable for five minutes (`Cache-Control: max-age=300`).

The tenant-prefixed routes (`/api/tenants/{tenantId}/...`), which the web interface uses, are unchanged.

### Creates that name no tenant

A create writes its row in the tenant of the request scope. On the non-prefixed route:

| Caller | With `X-Tenant-Ids: B` | Without the header |
|:--|:--|:--|
| Belongs to one tenant | row in B | row in that tenant |
| Belongs to several tenants | row in B | `400` with `TENANT_WRITE_SCOPE`, nothing written |

The rule covers the creates and the upserts of tags, tag rules, teams, players, payloads, documents, endpoints, security platforms, connector instances, injectors, injector contracts, inject expectation traces, atomic testings, tenant groups, roles and users, the imports of a simulation, a scenario, a threat arsenal, and of endpoints from a CSV file, and the creation of a threat arsenal item. The duplicates of a simulation, a scenario, an atomic testing, a mapper, a payload and a threat arsenal item refuse a scope of several tenants the same way, and so does an autonomous run that provisions its own scenario. A caller of several tenants that belonged to the default one wrote in the default tenant until now.

## Impact

API clients that call these endpoints on the non-prefixed route with an `X-Tenant-Ids` header naming a tenant other than the default one read and write that tenant, and are authorized with their rights in that tenant. A client of several tenants that calls a write route of the table above without the header acts in the default tenant. A client in several tenants that sets an organization through `PUT /api/me/profile` without the header receives `400`.

The collectors, the EDR integrations and the agent install scripts call the expectation polls, the endpoint read and update and the agent installer on the non-prefixed route, mostly without the header:

* A caller that belongs to one tenant, the default one, receives the same expectations, endpoint, token and install command as before. This covers every single-tenant deployment.
* A caller that belongs to several tenants, the default one among them, receives those of the default tenant, read with the rights it holds there.
* A caller that belongs to several tenants but not to the default one receives `400`, and an empty list on the logging poll while the Logging expectation feature is disabled.
* A caller that belongs to one tenant other than the default one and passes the access check on the non-prefixed route receives those of its own tenant, where it received those of the default tenant: an empty list of expectations, a `404` on the endpoint, the default tenant's token and install command.
* A request whose header names a tenant the caller does not belong to receives `403`. A request whose header names several tenants receives `400` on the expectation polls, the agent installer and the write routes above.
* A collector that answers an expectation with `PUT /api/injects/expectations/{id}` or `PUT /api/injects/expectations/bulk`, mostly without the header, follows the rule of the polls: a collector of one tenant acts in its tenant, a collector of several tenants acts in the default tenant when it belongs to it and receives `404` for an expectation of another tenant, and `400` otherwise.

On the non-prefixed route, the access check of these endpoints reads the rights the caller holds in the tenants of the request scope, as the table above describes.

An API client that belongs to no tenant, such as a platform administrator, reads no tenant data on the non-prefixed route: the user reads answer `400` with `TENANT_MEMBERSHIP_REQUIRED`, and a Scenario, a Simulation, an Inject or a custom Dashboard read by id answers `404`. It reads the platform users on `/api/platform-users`, and the data of a tenant once it is a member of that tenant.

A collector, an injector or an agent whose identity belongs to several tenants and calls one of the creates above without the header receives `400`, at registration for most of them. Configure it with the prefixed route of its tenant or with `X-Tenant-Ids` naming that tenant. A connector built on the Python client (`pyoaev`) takes its tenant from `OPENAEV_TENANT_ID` (`openaev.tenant_id` in its configuration file) and then calls the prefixed routes. The OpenAEV agent and implant always call the prefixed routes and are not affected.

## Migration guide

Name the target tenant, either with the prefixed route `/api/tenants/{tenantId}/...` or with `X-Tenant-Ids: {tenantId}`, on every call that writes a tenant-scoped value.

Configure a collector, an EDR integration or an agent install script of a tenant other than the default one, or of several tenants, with the prefixed route of its tenant, for example `/api/tenants/{tenantId}/injects/expectations/prevention/{sourceId}` and `/api/tenants/{tenantId}/agent/installer/openaev/token`, or with `X-Tenant-Ids` naming that single tenant. An install script that sends `Accept: text/plain` receives the status and its code as plain text.

To read the connector image of a tenant, call the prefixed route, for example `/api/tenants/{tenantId}/collectors/{type}/image`, or send `X-Tenant-Ids` with that single tenant. Clients that cache images rely on the prefixed routes, since the non-prefixed image responses are not stored.

## Validation checklist after upgrade

1. With `X-Tenant-Ids: {tenantId}`, read a finding of that tenant through `GET /api/findings/{id}` and confirm it answers `200`.
2. Update a profile organization with the header and confirm the organization shows in that tenant.
3. With `X-Tenant-Ids: {tenantId}`, as a user who holds `ACCESS_CHANNELS` only in that tenant, call `GET /api/channels` and confirm it answers `200`.
4. With `X-Tenant-Ids` naming a tenant of the same user where it does not hold `ACCESS_CHANNELS`, call `GET /api/channels` and confirm it answers `403`.
5. As a user of several tenants who holds `ACCESS_CHANNELS` in some of them only, call `GET /api/channels` without the header and confirm it answers `403` with `TENANT_SCOPE_FORBIDDEN`.
6. Request `GET /api/tenants/{tenantId}/collectors/{type}/image` and confirm it answers `200` with `Cache-Control: max-age=300`, then the same image on `GET /api/collectors/{type}/image` with `X-Tenant-Ids: {tenantId}` and confirm `Cache-Control: no-store`.
7. As a collector of a tenant, poll `GET /api/injects/expectations` with `X-Tenant-Ids: {tenantId}` and without the header, and confirm each answer lists the expectations of that tenant.
8. Download the agent installer token with `GET /api/agent/installer/openaev/token`, with and without `X-Tenant-Ids: {tenantId}`, and confirm it is the token shown in the agent install dialog of that tenant.
