# Android agent payloads

Ready-to-create OpenAEV **Command** payloads for the Android agent, one per `oaev://` marker the
agent implements. The `V20261203_Mobile_payloads` datapack seeds these payloads per tenant behind
the `ANDROID_AGENT` flag; the request bodies are kept here too, reusable and versioned, for creating
one by hand against a server where the datapack has not run.

## How a marker becomes a payload

Each payload is a **Command** payload whose `command_content` is an `oaev://` marker. When the
implant fetches it, it recognises the marker and runs the technique **in-process through Android
APIs** instead of a shell command (see `app/.../techniques/NativeTechniques.kt` and the technique
files next to it). Benefits: no shell, no downloaded binary, and access to Java-only APIs that most
ATT&CK Mobile techniques need.

- `command_content` is stored **in clear**; the server base64-encodes it when the implant fetches
  it (`/executable-payload`), and the implant base64-decodes it — the same path as the desktop
  implant.
- `command_executor` is `sh`. The implant ignores the executor for an `oaev://` marker (it never
  shells out), but it rejects the Windows-only executors `psh` / `cmd`.
- Everything is gated by the `ANDROID_AGENT` preview feature: with the flag off, no Android job is
  built and the payloads cannot run.

## Markers implemented on the agent

| Payload file | Marker | Technique | ATT&CK Mobile |
|---|---|---|---|
| `discovery-packages.json` | `oaev://discovery/packages` | Installed packages (user + system) | T1418 Software Discovery |
| `discovery-device.json` | `oaev://discovery/device` | Device, OS and identifiers | T1426 System Information Discovery |
| `discovery-network.json` | `oaev://discovery/network` | Network interfaces and addresses | T1422 System Network Configuration Discovery |
| `discovery-all.json` | `oaev://discovery/all` (alias `oaev://discovery`) | The three Discovery techniques in one run | — (composite) |
| `discovery-accessibility.json` | `oaev://discovery/accessibility` | Enabled accessibility services (input-capture surface) | T1417 Input Capture |
| `discovery-notifications.json` | `oaev://discovery/notifications` | Enabled notification listeners (surface) | T1517 Access Notifications |
| `evasion-sandbox.json` | `oaev://evasion/sandbox` | Emulator / rooted / debuggable detection | T1633 Virtualization/Sandbox Evasion |
| `access-contacts.json` | `oaev://access/contacts` | Contacts access — count only | T1636 Protected User Data |
| `access-first-contact.json` | `oaev://access/first-contact` | First contact read in full (id, display name) | T1636 Protected User Data |
| `access-sms.json` | `oaev://access/sms` | SMS inbox access — count only | T1636 Protected User Data |
| `access-last-sms.json` | `oaev://access/last-sms` | Newest inbox SMS read in full (sender, body) | T1636 Protected User Data |
| `access-notifications.json` | `oaev://access/notifications` | This app's notification-listener access | T1517 Access Notifications |
| `eicar-detection.json` | `oaev://detection/eicar` | Drops the benign EICAR file for an MTD to detect | — (scanner test, see below) |

The count-only techniques (`access/contacts`, `access/sms`, `access/notifications`) report a **count
or an access status only** (never a contact, a message body or notification content) and say
`not granted` when the permission is denied, so they prove capability without exfiltrating anything.
`access/first-contact` and `access/last-sms` go further and **read the record in full** (contact id
and name; SMS sender, timestamp and body) to demonstrate actual exfiltration — use them against test
data only.

The ATT&CK Mobile patterns above (T1418, T1422, T1426, T1633, T1417, T1517, T1636) are seeded per
tenant by the `V20261202_Mobile_attack_patterns` datapack behind the `ANDROID_AGENT` flag.

### EICAR — the odd one out

`eicar-detection.json` drops the industry-standard **EICAR** anti-malware test file (benign, not
real malware) into Downloads, named after the implant signature
`oaev-implant-<injectId>-agent-<agentId>`. A mobile scanner such as Microsoft Defender for Endpoint
detects it, and the `microsoft-defender` collector correlates the alert back to the inject **by that
file name**. It carries **no ATT&CK tag on purpose**: EICAR is a scanner detection test, not an
attacker technique.

## Create a payload

The `ANDROID_AGENT` preview feature must be enabled on the server.

### From the UI

Threat Arsenal → Payloads → Create → **Command**, then copy the fields from the JSON file (type
Command, platform Android, executor `sh`, the marker as command content, expectations Detection +
Prevention). To map the finding to MITRE, add the ATT&CK technique from the table above as the
payload's attack pattern.

### From the API

`POST /api/payloads` (or `POST /api/tenants/<tenantId>/payloads` when a tenant must be selected
explicitly), with your session cookie or bearer token. `payload_attack_patterns` is left empty in
the files because an attack pattern's id is a per-tenant value — tag the payload with the technique
from the table after creating it (or in the UI).

```bash
# One payload
curl -sS -X POST "$OPENAEV_URL/api/payloads" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer $OPENAEV_TOKEN" \
  --data-binary @eicar-detection.json

# All of them
for f in *.json; do
  curl -sS -X POST "$OPENAEV_URL/api/payloads" \
    -H "Content-Type: application/json" \
    -H "Authorization: Bearer $OPENAEV_TOKEN" \
    --data-binary @"$f" && echo " <- $f"
done
```
