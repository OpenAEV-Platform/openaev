# Finding asset and player filters

!!! info ""

    * **Introduced in**: `OpenAEV [MigrationVersion]`

## Description of changes

A Finding is now detected on a single location: one Asset, one Player, or no location. The search filters of the
Findings list follow that model and become singular:

| Former filter key | New filter key  | Matches                                       |
|:------------------|:----------------|:----------------------------------------------|
| `finding_assets`  | `finding_asset` | Findings located on one of the given Assets   |
| `finding_users`   | `finding_user`  | Findings located on one of the given Players  |

mais The Findings search endpoints still accept the former keys and read them as the new ones. A notification trigger
that watches Findings and is written with a former key is stored with the new one.

`finding_teams` and `finding_asset_groups` keep their keys: they now match the Findings located on a Player of the
given Teams, and on an Asset of the given Asset groups.

A Finding no longer belongs to a Team directly. A Finding that was only linked to Teams has no location, and the Team
and Organization pages no longer list it.

The `finding_assets`, `finding_teams` and `finding_users` fields of a Finding read stay in the response, filled from
its location. On `GET /api/findings/{id}`, they are deprecated attributes: name them in `included_attribute_values`
to receive them.

The Finding events of the live stream no longer carry `finding_asset_groups`: read the asset groups of a Finding,
static and dynamic, from the Findings API.

The upgrade renames the keys in the notification triggers that watch Findings. The web interface forgets the filters
saved in the browser for the Findings lists.

## Migration

Replace `finding_assets` with `finding_asset` and `finding_users` with `finding_user` in the filters your API clients
send to the Findings search endpoints: the former keys are deprecated.

## What's next?

- [Breaking changes](../breaking-changes.md) -- The breaking changes of every version
