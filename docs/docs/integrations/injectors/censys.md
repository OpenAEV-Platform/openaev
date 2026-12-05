# Censys Injector

The Censys Injector queries the Censys Platform API to discover an organization's external attack surface: exposed
hosts, open ports, certificates and the TLS posture of each service. It complements the Shodan Injector, and its **Domain discovery** contract creates
the hosts it finds as Assets, so a later Inject (for example the
[TLS and post-quantum readiness Injector](tls-pqc.md)) can target them.

## Requirements

- An OpenAEV platform reachable from the Injector, with its RabbitMQ broker.
- A Censys Platform API personal access token (`CENSYS_API_TOKEN`), and outbound access to
  `https://api.platform.censys.io`. The legacy Search API ID and secret (`CENSYS_API_ID`, `CENSYS_API_SECRET`) still
  work for one release as a deprecated fallback, used only when no token is set.

To deploy the Injector, see [Deploy Injectors](deploy-injectors.md). Its parameters are listed in the
[Injector README](https://github.com/OpenAEV-Platform/injectors/tree/main/censys).

| Parameter | Environment variable | Default | Description |
|---|---|---|---|
| API token | `CENSYS_API_TOKEN` | | Censys Platform API personal access token (operator credential, never logged). |
| Organization ID | `CENSYS_ORGANIZATION_ID` | | Optional: the searches use this Censys organization's credits. |
| Base URL | `CENSYS_BASE_URL` | `https://api.platform.censys.io` | Base URL of the Censys API. |
| API ID, API Secret | `CENSYS_API_ID`, `CENSYS_API_SECRET` | | Deprecated: legacy Search API credentials, used only without a token. |
| Results per page | `CENSYS_PER_PAGE` | 50 | Results requested per page (Censys maximum: 100). |
| Max pages | `CENSYS_MAX_PAGES` | 10 | Maximum number of result pages followed, to bound API usage. |

## Inject contracts

Every contract searches with `POST /v3/global/search/query` of the Censys Platform API.

| Contract | Censys records | Outputs |
|---|---|---|
| **Censys - Host search** | hosts | `hosts` (matching IPv4 addresses), `ports` (distinct ports), `tls_posture`, `exposures`, `tls_findings` |
| **Censys - Certificate search** | certificates | `certificates` (matching SHA-256 fingerprints) |
| **Censys - Domain discovery** | hosts | `found_assets` (Assets), `hosts`, `ports`, `certificates`, `out_of_scope`, `tls_posture`, `exposures`, `tls_findings` |

The host and certificate search contracts take one mandatory **Censys search query** in the
[Censys Query Language](https://docs.censys.com/docs/censys-query-language) (CenQL), for example
`host.services.port: 443` for hosts or `cert.parsed.subject.organization: "Example"` for certificates. They do not
target Assets: scope the search with the query. A query saved in the legacy Search API syntax must be rewritten in CenQL.

## TLS posture and verdict

For each TLS service found, the Injector reads what Censys states (protocol versions, the key exchange group the
server picked, the post-quantum groups it accepts, the leaf key) and scores it with the **Not vulnerable** vulnerability
expectation, with the rules of the [TLS and post-quantum readiness Injector](tls-pqc.md):

| Output | Type | Content |
|---|---|---|
| `tls_posture` | text | One line per service, for example `192.0.2.10:443, TLS 1.2/TLS 1.3, kex X25519MLKEM768 (post-quantum hybrid), leaf RSA 2048`. |
| `exposures` | cve | A **high** Finding per service and exposure: `TLS-PQC-CLASSICAL-KEY-EXCHANGE` (classical-only key exchange) or `TLS-PQC-LEGACY-PROTOCOL` (a protocol older than TLS 1.2). It fails the expectation. |
| `tls_findings` | vulnerability | A **medium** Finding per leaf key below the RSA 3072 transition floor; it never fails the expectation. |

A service whose key exchange class Censys does not state gets no verdict: passive data never claims what it did not
see.

## Domain discovery

The **Censys - Domain discovery** contract is the Censys counterpart of Shodan Domain Discovery: it starts from a seed
domain and returns the hosts Censys knows for it, as OpenAEV Assets.

| Field | Description |
|---|---|
| **Seed domain(s)** | Mandatory, comma-separated, for example `example.com`. |
| **Organization** | Optional: also match the certificates whose subject organization is this value. |
| **Auto-Create assets** | Off by default. On: the in-scope hosts are sent as `found_assets` and OpenAEV creates them as Assets. |
| **Also create out-of-scope assets** | Off by default, read only with **Auto-Create assets** on: out-of-scope hosts are created too, tagged `pqc-scope:to-confirm`. |

The query matches the seed in the host DNS names, the reverse DNS names and the names of the certificates the host
presents, plus the certificate subject organization when one is given.

!!! note "Scope guard"

    A host is in scope when one of its names is the seed domain or a subdomain of it (`example.com`,
    `www.example.com`); a look-alike such as `example.com.evil.io` or `notexample.com` is not. Only in-scope hosts
    become Assets by default, one Asset per in-scope name with every IP Censys gave for it, tagged `source:censys.io`
    and `pqc-scope:in-scope`. Out-of-scope hosts (a shared CDN, a certificate that also names another domain) are
    listed in the `out_of_scope` output and are never created unless **Also create out-of-scope assets** is ticked, in
    which case they carry `pqc-scope:to-confirm`.

    An Asset that already exists (same hostname and IP, created by another source or by hand) keeps its tags: it
    does not get `pqc-scope:in-scope`. Add the tag by hand, or include the other sources' tags in the group, and rely
    on **Scope domains** in tls-pqc.

### Outputs

| Output | Type | Content |
|---|---|---|
| `found_assets` | asset | The endpoints to create (sent only with **Auto-Create assets** on): name, hostname, IPs, tags. |
| `hosts` | IPv4 | The IPv4 addresses of the in-scope hosts. |
| `ports` | port | The distinct ports their services expose. |
| `certificates` | text | One line per TLS service: `ip:port sha256 <fingerprint>, signature <algorithm>, key <type> <size>, issuer <dn>, <TLS version>`, each part present when Censys returned it. |
| `out_of_scope` | text | The hosts held out of scope, to confirm. |
| `tls_posture`, `exposures`, `tls_findings` | text, cve, vulnerability | The TLS posture of the in-scope hosts and its verdict (see [TLS posture and verdict](#tls-posture-and-verdict)). |

The certificate line keeps what a post-quantum review needs from passive data (signature algorithm, key type and size,
issuer, negotiated TLS version); the [TLS and post-quantum readiness Injector](tls-pqc.md) then checks each Asset
actively.

!!! example

    Run **Censys - Domain discovery** on `example.com` with **Auto-Create assets** on. Create a dynamic Asset group on
    the tag `pqc-scope:in-scope`, then target it with the TLS and post-quantum readiness Inject, its **Scope domains**
    set to `example.com`: only hosts of `example.com` are probed, even if another source added an Asset to the group.

## What's next?

- [Deploy Injectors](deploy-injectors.md) -- Deploy and configure external Injectors
- [TLS and post-quantum readiness Injector](tls-pqc.md) -- Check the post-quantum readiness of the discovered Assets
- [Censys Injector README](https://github.com/OpenAEV-Platform/injectors/tree/main/censys) -- Parameters and manual deployment
