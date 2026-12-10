# OpenAEV technical documentation

The OpenAEV user documentation lives at [filigran.io/docs](https://filigran.io/docs/).

This folder only keeps the technical documentation for the people who work on the code. It is plain Markdown, read on
GitHub or in your IDE. Nothing here is built or published.

| Page | What it covers |
| --- | --- |
| [Tenant isolation](tenant-isolation.md) | How tenant isolation works in the code, and how to add a tenant table |
| [Attack path](attack-path.md) | The attack path data model, its graph rebuild, its API and its seed |
| [Injector development](injectors.md) | Build a custom Injector |
| [Collector development](collectors.md) | Build a custom Collector |
| [Translations](translations.md) | Add and check the frontend translations |
| [REST API](rest-api.md) | Authentication, common patterns, rate limiting and the endpoints that need more than Swagger |
| [Bulk snapshot export](bulk-snapshot.md) | The endpoints that export a Tenant inventory page by page |

ADRs, skills, instructions and agents link to these pages: when you rename or move one, update those links in the same PR.

## Executor scripts

[`docs/integrations/executors/assets/`](docs/integrations/executors/assets/) holds the subprocessor scripts that users
upload to their EDR for the Microsoft Defender, Palo Alto Cortex and SentinelOne executors. They are not documentation,
but the user documentation links to them on GitHub: keep their path.
