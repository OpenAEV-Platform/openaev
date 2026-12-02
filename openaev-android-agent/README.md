# OpenAEV Android agent

A Breach &amp; Attack Simulation (BAS) agent for Android. It registers the phone as an OpenAEV
**Endpoint**, polls the server for jobs, runs the payloads on the device, and reports the results
back as execution traces — the same loop as the desktop agents, on a platform OpenAEV did not cover
before (Windows, Linux, macOS only).

> **What it is for.** Like the other OpenAEV agents, it does **not** protect the phone. It
> *simulates* attacker techniques so OpenAEV can check whether a Mobile Threat Defense (MTD) or MDM
> stack — Microsoft Defender for Endpoint, Lookout, Zimperium… — actually detects or blocks them.
> It runs with the app's own sandbox rights, **never as root**.

> **Preview feature.** Everything is gated server-side by the `ANDROID_AGENT` preview feature, off
> by default. With the flag off, the server builds no Android job and nothing reaches a phone.

Android only. iOS is out of scope (strict sandbox, no shell, no background polling).

## How it works

```
server                         agent (foreground service)        implant (same APK)
  | <--- POST /api/endpoints/register ---- |   register the device as an Android endpoint
  | <--- POST /api/endpoints/jobs -------- |   poll for jobs, every 30 s
  | ----- job (Android marker) ----------> |
  | <--- DELETE /api/endpoints/jobs/{id} - |   acknowledge the job
  |                                        | --> start implant (injectId, agentId)
  | <--- GET .../executable-payload ------ |        fetch the payload
  |                                        |        run it (sh -c, or an oaev:// technique)
  | <--- POST .../callback (output) ------ |        report stdout / stderr / exit code
  | <--- POST .../callback (complete) ---- |        final COMPLETE trace, so the inject leaves PENDING
```

The five endpoints it calls live in `OpenAevApi.kt`. The loop (register → poll → run → ack) is in
`AgentLoop.kt`; it polls every 30 seconds.

### Architecture — one APK, two roles

- **Agent service** (`agent/AgentService.kt`): a foreground service (type `specialUse`, with a
  discreet low-priority notification so Android does not kill it) that registers the device, polls
  jobs and acknowledges them.
- **Implant** (`implant/Implant.kt`): in the same process. Given an inject id + agent id, it fetches
  the payload, runs it, and reports the output plus a final COMPLETE trace. Nothing is downloaded
  and no separate binary is executed — the desktop command uses `curl` (absent on Android) and
  downloads a binary (forbidden since Android 10), which the embedded implant avoids.

The Android job command is a simple marker; the app runs its embedded implant instead of a shell
script.

## What the agent registers

On `register` it sends (`DeviceInfo.kt`): platform `Android`, architecture (`arm64` / `x86_64` /
`Unknown`), IP addresses, MAC addresses (best effort — Android 11+ hides the real ones), a hostname
sanitised to an RFC 1034 label, the user from `whoami` (e.g. `u0_aXXX`), agent version, and
`installation_mode = apk`. The device id (`asset_external_reference`) is the stable Android id.

## What the agent can execute

A job carries a **Command** payload. The implant handles two kinds of content:

### 1. Shell commands

Any `command_content` that is not an `oaev://` marker is run with `sh -c` (`implant/ShellRunner.kt`),
as the app's sandbox user, never root, with a 5-minute timeout. Windows executors (`psh`, `cmd`) are
rejected. `#{location}` is expanded to the app's files dir.

What the Android sandbox allows, as a demo point: `whoami` → `u0_aXXX`; `getprop`, `ls /system/bin`
→ work; `ls /data/data` → denied; `ls /sdcard` → limited since Android 11.

### 2. Native `oaev://` techniques (no shell)

A `command_content` of `oaev://…` runs an Android API technique **in-process** instead of a shell
command (`techniques/NativeTechniques.kt`), so no new payload type is needed server-side. Each is
tagged with its ATT&CK Mobile technique.

| Marker | What it does | ATT&CK Mobile |
|---|---|---|
| `oaev://discovery/packages` | List installed packages (user + system) | T1418 Software Discovery |
| `oaev://discovery/device` | Device, OS, identifiers, adb/dev flags, emulator heuristic | T1426 System Information Discovery |
| `oaev://discovery/network` | Network interfaces and addresses | T1422 System Network Configuration Discovery |
| `oaev://discovery/all` (alias `oaev://discovery`) | The three Discovery techniques in one run | — |
| `oaev://discovery/accessibility` | Enabled accessibility services (input-capture surface) | T1417 Input Capture |
| `oaev://discovery/notifications` | Enabled notification listeners (surface) | T1517 Access Notifications |
| `oaev://evasion/sandbox` | Emulator / rooted / debuggable detection | T1633 Virtualization/Sandbox Evasion |
| `oaev://access/contacts` | Contacts access — **count only** | T1636 Protected User Data |
| `oaev://access/first-contact` | First contact read in full (id, display name) | T1636 Protected User Data |
| `oaev://access/sms` | SMS inbox access — **count only** | T1636 Protected User Data |
| `oaev://access/last-sms` | Newest inbox SMS read in full (sender, body) | T1636 Protected User Data |
| `oaev://access/notifications` | This app's notification-listener access | T1517 Access Notifications |
| `oaev://detection/eicar` | Drops the benign EICAR test file for an MTD to detect | — (scanner test) |

The count-only techniques (`access/contacts`, `access/sms`, `access/notifications`) report a **count
or an access status only** (never a contact, a message body or notification content) and say
`not granted` when the permission is denied, so they prove capability without exfiltrating anything.
The `access/first-contact` and `access/last-sms` techniques go further and **read the record in
full** (contact id and name; SMS sender, timestamp and body) to demonstrate actual data exfiltration
— use them against test data only.

`oaev://detection/eicar` drops the industry-standard EICAR anti-malware test file (benign) into
Downloads, named after the implant signature `oaev-implant-<injectId>-agent-<agentId>` so an MTD's
detection can be correlated back to the inject by the Microsoft Defender collector.

Ready-to-create payload bodies for every marker, and how to create them, are in
[`tools/payloads/`](tools/payloads/README.md).

## Enrollment

- **QR, two codes** (from the OpenAEV Agents page, behind the flag): one to download the APK, one
  `openaev-agent://enroll?url=…&token=…` deep link to configure and start the agent. No command to
  type on the phone.
- **Deep link safety**: any app or web page can open that link, so a link that changes the server
  URL or token is applied only after an on-device **confirmation dialog** (`ui/MainActivity.kt`);
  it is never applied silently.
- **Manual**: type the server URL and token on the config screen.

## Configuration storage (hardening)

The server URL and token are **never stored in clear**. They are sealed with AES-GCM under a
non-exportable **Android Keystore** key (`agent/SecretBox.kt`, `agent/KeystoreKey.kt`): a copy of
the app's files is not enough to read the token. Plaintext values from older installs are migrated
and deleted on first launch; a value that no longer decrypts is dropped and the agent asks to be
enrolled again. Cloud backup and device-transfer exclude the app data, and the config screen never
shows the saved token.

## Lifecycle &amp; resilience

- **Foreground service** with a partial wake lock so the 30 s poll keeps ticking with the screen
  off (`agent/AgentService.kt`).
- **Start on boot** (`agent/BootReceiver.kt`) once enrolled, unless the user pressed Stop.
- **Watchdog** (`agent/AgentWatchdog.kt`, `agent/WatchdogReceiver.kt`): an AlarmManager alarm
  restarts the agent if the process is killed or the task is swiped away.
- **Battery exemption** (`agent/BatteryExemption.kt`): asks to be exempt from Doze / app standby.

## Permissions requested (and why)

`INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE` (+ `SPECIAL_USE`), `POST_NOTIFICATIONS`
(for the service notification), `RECEIVE_BOOT_COMPLETED` (auto-start), `WAKE_LOCK` (poll with the
screen off), `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (survive Doze), `QUERY_ALL_PACKAGES` (Software
Discovery — itself a signal an MDM should flag). Contacts / SMS / accessibility / notification-
listener access are **not** declared as auto-granted: the `access/*` techniques report whether they
are granted, which is the point.

## Build &amp; run

```bash
# Build the debug APK
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk

# Unit tests (host JVM) and on-device tests (needs a running emulator/device)
./gradlew testDebugUnitTest
./gradlew connectedDebugAndroidTest
```

- `minSdk` 26, `targetSdk` 37, Kotlin. Debug builds trust a self-signed server certificate and
  allow cleartext to a local mock server (`src/debug/`); release builds do not.
- From the emulator, the host PC is `10.0.2.2`; the default server URL is `https://10.0.2.2:8080`.
- `tools/mock_server.py` is a minimal stand-in OpenAEV server for testing the loop without a full
  backend.
- The server serves the APK for QR enrollment from `GET /api/tenants/{tenantId}/agent/android/apk`
  (public, behind the flag); the agents page puts the current tenant in the QR code.
  CI builds the debug APK (`📱 Android Agent Build` job) and bundles it in the backend jar as
  `android-agent/openaev-agent.apk`, so every CI-built jar and Docker image serves it.
  `openaev.android-agent.apk-path` picks the APK: `application.properties` sets it to that bundled
  copy (`classpath:android-agent/openaev-agent.apk`); it also takes a `file:` location or a plain
  file path. A backend built locally has no bundled APK: `application-dev.properties.example` points
  it at `openaev-android-agent/app/build/outputs/apk/debug/app-debug.apk` (relative to the
  backend's working directory). Point it at a signed APK to replace the bundled one.
- The CI APK is signed with the runner's throwaway debug key, so its signature changes with every
  build and a phone must uninstall the agent before installing a newer one. A stable release
  signing key is still to be set up.

## Limits &amp; follow-ups

- Runs with the app sandbox rights only (never root). This protects against file copies and backups,
  not against a rooted device actively abusing the Keystore.
- The enrollment link (token included) stays in the Android recent-apps task record until the app is
  removed from recents.
- Not done yet: iOS, distribution via MDM or a managed Play Store, dropping the
  debug trust-all, renaming the `applicationId` from `com.example.openaev_agent` to
  `io.openaev.agent`, and broader test coverage.
