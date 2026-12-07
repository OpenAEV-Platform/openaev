# TLS and post-quantum readiness Injector

The TLS and post-quantum readiness Injector checks what your TLS endpoints actually negotiate, as an Inject of a
Scenario. For every target host and port, it connects as a plain TLS client and reports the TLS versions the server
accepts, whether it negotiates a hybrid post-quantum key exchange, and the weaknesses of the certificate chain it sends.
Each problem becomes a Finding on the Asset it was found on, so OpenAEV keeps the proof of what each endpoint you own
negotiates, and the same Inject is the retest after a fix.

## Why use it?

Traffic recorded today can be decrypted once a cryptographically relevant quantum computer exists ("harvest now,
decrypt later"). The NSA advisory "Immediate Actions to Push Toward Post-Quantum" asks organizations to move to TLS 1.3
with a hybrid post-quantum key exchange, to modernize trust anchors (RSA 3072 or P-384 roots) and to plan the
certificate migration.

An inventory says what is deployed. This Injector validates what each endpoint negotiates, endpoint by endpoint, and
attaches the result to the Asset:

- the endpoints that are not post-quantum ready show up as Findings on their Asset;
- the endpoints that are post-quantum ready are listed per Asset in the execution report, so the Asset view covers both.

## What it checks

For each endpoint, the Injector runs `openssl s_client` handshakes with OpenSSL 3.5 or later, bundled in its image:

1. One handshake that offers TLS 1.2 and 1.3 with the groups `X25519MLKEM768:X25519:secp256r1:secp384r1`, hybrid
   first. It gives the negotiated version, cipher and key exchange group, and the certificate chain the server sends.
2. One handshake pinned to each version (TLS 1.0, 1.1, 1.2 and 1.3). It gives the versions the server accepts. TLS 1.0
   and 1.1 are offered at OpenSSL security level 0, otherwise OpenSSL 3 does not offer them at all.

The certificate chain is then analyzed: for each certificate, its subject, issuer, CA flag, expiry, signature
algorithm, and public key algorithm, size and curve. ML-DSA and SLH-DSA keys are named when present.

An endpoint is **post-quantum ready** when it negotiates `X25519MLKEM768` (ML-KEM-768 with X25519), accepts neither TLS
1.0 nor TLS 1.1, and sends no CA certificate on an ECDSA P-256 key.

!!! note "A safe check"

    The Injector only performs TLS handshakes. It sends no application data, no exploit traffic and no payload, and
    it does not change anything on the target. Each endpoint costs at most five handshakes.

## Requirements

- An OpenAEV platform reachable from the Injector, with its RabbitMQ broker.
- OpenSSL 3.5 or later. The Docker image bundles it, and its build fails when `openssl list -kem-algorithms` does not
  list `MLKEM768`. For a manual deployment, OpenSSL 3.5 or later must be on the `PATH`: an older OpenSSL never
  negotiates the hybrid group, so every endpoint would be reported without it.
- Network access from the Injector to the target hosts and ports.

To deploy the Injector, see [Deploy Injectors](deploy-injectors.md). Its parameters are listed in the
[Injector README](https://github.com/OpenAEV-Platform/injectors/tree/main/tls-pqc).

| Parameter | Environment variable | Default | Description |
|---|---|---|---|
| Handshake timeout | `TLS_PQC_DEFAULT_PROBE_TIMEOUT_SECONDS` | 10 | Timeout of one handshake when the Inject leaves it empty. |
| Scan time limit | `TLS_PQC_SCAN_TIMEOUT` | platform threshold minus 60 seconds | Ceiling of a whole run. Endpoints not reached are reported as not checked. |

## How to run a check

1. Open a Scenario or a Simulation and add an Inject.
2. Select the **TLS and post-quantum readiness check** contract (MITRE ATT&CK T1595, Active Scanning).
3. Choose the targets:
    - **Assets** or **Asset groups**: the Injector probes the address given by the **Targeted assets property**
      (automatic, hostname, seen IP or local IP), and attaches each Finding to its Asset;
    - **Manual**: a comma-separated list of `host`, `host:port` or `https://host[:port]`. The scheme and the path of a
      URL are dropped, and a target with a port keeps its own port. A manual target has no Asset, so its Findings
      carry no Asset.
4. Set **TLS ports to check** (comma-separated, default `443`) and, if needed, **Timeout per handshake**.
5. Optionally set **Scope domains** and **Out-of-scope hosts confirmed** (see [Scope guard](#scope-guard)).
6. Keep the **Post-quantum ready** expectation, selected by default: a vulnerability expectation scored per target
   (see [Verdict](#verdict)).
7. Launch the Inject.

!!! example

    Target the Asset group of your public web servers with ports `443, 8443`. Each server that still negotiates
    `X25519` only gets a high Finding `TLS-PQC-CLASSICAL-KEY-EXCHANGE` on its Asset and fails its expectation. After
    the fix, replay the same Inject: the Finding is not detected again and the expectation succeeds.

## Verdict

A weak TLS posture is a vulnerability proven by a probe, so each target Asset is scored with a vulnerability
expectation (success means not vulnerable), never a manual one:

- **Vulnerable:** the key exchange is classical only (no hybrid `X25519MLKEM768`, exposed to harvest now, decrypt
  later), or a protocol older than TLS 1.2 is accepted. Each is a **high** Finding, sent in the `exposures` output.
- **Not vulnerable:** the hybrid key exchange is negotiated and only TLS 1.2 or later is accepted.
- Certificate Findings (a key below the RSA 3072 transition floor, a CA on ECDSA P-256) and TLS 1.3 missing are
  **medium** Findings: migration debt, they never fail the expectation.
- An endpoint whose handshake failed, or that the scan time limit left unchecked, gets no verdict.

Each Asset gets its own execution trace, naming the verdict and, per endpoint, the negotiated protocol, the key
exchange group and the certificate chain keys.

## Scope guard

Two optional fields keep the Injector from probing hosts outside your perimeter:

| Field | Description |
|---|---|
| **Scope domains** | Comma-separated domains. When set, only these domains and their subdomains are probed. Empty: every target is probed. |
| **Out-of-scope hosts confirmed** | Comma-separated host names or IPs you confirmed: probed even outside the scope domains. |

With scope domains set, an endpoint is probed only when its host is a scope domain or one of their subdomains, when
the Asset it stands for has such a hostname (an Asset targeted by its IP), or when the host is listed among the
confirmed out-of-scope hosts. A look-alike such as `example.com.evil.io` or `notexample.com` is not in scope of
`example.com`. Every other endpoint is held back: it is never probed, it is named in the execution message
(`N held back out of scope (not probed): host:port, ...`) and in `action_output` (`out_of_scope`), and the Inject ends
`WARNING`. When every target is out of scope, nothing is probed and the Inject ends `ERROR`.

The guard pairs with the [Censys Domain discovery](censys.md#domain-discovery) contract: the Assets it creates carry
the tag `pqc-scope:in-scope` or `pqc-scope:to-confirm`. Target a dynamic Asset group on the first tag (plus the Assets
you add by hand) and repeat the seed domain in **Scope domains**, so an Asset from another source or a mistagged one is
still not probed outside the seed domain, even if another source, such as Shodan Domain discovery, which has no scope
guard and tags its Assets `source:shodan.io` only, added it to the group.

## Findings

Each Finding is attached to the Asset of its endpoint and named by one stable line, worded the same way on every run so
a replay matches the same Finding. Its kind is shown in brackets.

| Kind | Finding line | Meaning |
|---|---|---|
| no hybrid key exchange | `TLS-PQC-CLASSICAL-KEY-EXCHANGE` (high, `exposures` output) | The server negotiated a classical group only. Recorded traffic can be decrypted by a future quantum computer. Fails the expectation. |
| legacy protocol | `TLS-PQC-LEGACY-PROTOCOL` (high, `exposures` output) | The server still accepts TLS 1.0 or 1.1. Fails the expectation. |
| no TLS 1.3 | `<host>:<port>: TLS 1.3 not supported` | The hybrid key exchange needs TLS 1.3. |
| CA on P-256 | `<host>:<port>: CA certificate '<subject>' uses an ECDSA P-256 key, distrusted by Chrome from 15 March 2027` | A CA certificate of the chain will no longer be trusted by Chrome. |
| key below transition floor | `<host>:<port>: certificate '<subject>' key <algorithm> <bits> bits is below the <floor> transition floor` | A classical key below RSA 3072 or P-384, the interim floor before post-quantum certificates. |
| handshake failed | `<host>:<port>: TLS handshake failed (<reason>)` | No TLS handshake succeeded on this endpoint. |
| not checked | `<host>:<port>: not checked (scan time limit reached)` | The scan time limit was reached before this endpoint. |

A post-quantum ready endpoint is not a problem, so it never creates a Finding. It is listed in the
`pqc_ready_endpoints` output and, per Asset, in the execution report.

## Outputs

| Output | Type | Finding | Content |
|---|---|---|---|
| `findings` | vulnerability | Yes | One entry per medium problem: `asset_id`, `host`, `name` (the Finding line), `status` (its kind), `severity` (`medium`) and `details` (negotiated version and group, accepted versions). |
| `exposures` | cve | Yes | One high entry per endpoint and exposure: `id` (`TLS-PQC-CLASSICAL-KEY-EXCHANGE` or `TLS-PQC-LEGACY-PROTOCOL`), `host`, `severity`, `asset_id`. It fails the vulnerability expectation of its Asset. |
| `pqc_ready_endpoints` | text | No | The endpoints that passed every check. |
| `action_output` | action output | No | The full JSON report: per endpoint, the versions, group, cipher, chain and Finding lines, `by_asset`, the inventory per Asset, and `out_of_scope`, the endpoints held back by the [Scope guard](#scope-guard). |

The `by_asset` object of the report lists, for each Asset ID (an empty key for manual targets), the endpoints that are
ready, not ready, not checked, vulnerable and unreachable, with a detail line per endpoint:

```json
{
  "by_asset": {
    "<asset_id>": {
      "ready": ["www.example.com:443"],
      "not_ready": ["mail.example.com:443"],
      "not_checked": [],
      "vulnerable": ["mail.example.com:443"],
      "unreachable": [],
      "details": ["www.example.com:443 TLSv1.3, group X25519MLKEM768, chain RSA 2048, RSA 2048"]
    }
  }
}
```

The Injector ends the execution with the status `EXECUTED` when every endpoint answered, `WARNING` when some did not
(or when the scan time limit was reached, or when Assets had no address for the selected property), and `ERROR` when
none answered.

## Limits

- The chain is the one the server sends. The root certificate is usually not sent, so a root's key is reported only
  when the server includes it.
- A server that answers TLS 1.3 only to some groups is reported by what it negotiates with the offer above.
- STARTTLS protocols (SMTP, IMAP, LDAP) are not handled: point the Inject at the implicit TLS ports.
- Public certificate authorities do not issue ML-DSA certificates yet, so certificates stay classical: the key size
  Findings show which ones fall below the interim floor.

## What's next?

- [Deploy Injectors](deploy-injectors.md) -- Deploy and configure external Injectors
- [Injectors](injectors.md) -- Main types of Injectors
- [Censys Injector](censys.md) -- Discover the hosts of a domain and create them as Assets
- [TLS and post-quantum readiness Injector README](https://github.com/OpenAEV-Platform/injectors/tree/main/tls-pqc) -- Parameters and manual deployment
