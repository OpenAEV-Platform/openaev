# commons-codec 1.23.0: Snyk finding vs SAML login

Context: Snyk reports [SNYK-JAVA-COMMONSCODEC-22391319](https://security.snyk.io/vuln/SNYK-JAVA-COMMONSCODEC-22391319)
(CVE-2026-124077, High 8.2) on commons-codec 1.22.x. The fix is 1.23.0, which Spring Boot blocks on purpose.

## Why 1.23.0 breaks SAML

- commons-codec 1.23.0 enforces strict Base64 decoding of line-wrapped input.
- Shibboleth's `Base64Support`, which OpenSAML uses to decode the X.509 certificates in SAML metadata and
  `KeyInfo`, doesn't satisfy it.
- The decode fails with "Strict decoding: Missing or incomplete final line separator" or "Data follows the final
  line separator".
- The failure happens at startup, when the SAML relying-party registrations are built. A broken IdP certificate
  would stop SAML login from working.
- Spring Boot [#52143](https://github.com/spring-projects/spring-boot/issues/52143) blocks the upgrade for this
  reason. A [reproducer](https://github.com/rwinch/opensaml-commons-codec-1-23-0) shows the same failure, and
  [Jenkins hit it too](https://github.com/jenkinsci/jenkins/issues/27539) and reverted.

## Where this project stands

- Spring Boot 4.2.0 manages commons-codec at 1.22.1.
- SAML goes through OpenSAML 5.3.0 (`pom.xml`), with the code in `OpenSamlConfig` and the `Saml2*` classes under
  `io/openaev/config`.
- OpenSAML 5.3.0 pulls in shib-support 9.3.0, which has an opt-in whitespace fix for the Base64 decoding (set
  `net.shibboleth.shared.codec.base64.sanitizeWhitespace=true`). Without it, decoding behaves like 9.2.3 and fails
  the same way.
- The fix is not confirmed to work with 1.23.0. The Spring Boot issue's latest comment (Dec 5, 2026) says to keep
  the block in place until Shibboleth replaces its decoder or commons-codec relaxes its strictness. Shibboleth
  plans that work from early 2027.

## How exposed we are to the Snyk finding

- It affects 1.22.0 up to but not including 1.23.0, which covers the 1.22.1 we use.
- The flaw is in `GitIdentifiers`: a NUL byte in a tree entry name can make different trees produce the same Git
  tree ID or SWHID.
- Nothing in `openaev-api/src` references `GitIdentifiers`. The only commons-codec use found is `DigestUtils` in
  four test files (the search timed out once, so this may be incomplete).
- So the finding is very likely not exploitable here. It is reachable only if we hash externally supplied tree
  entry names.

## Options

1. **Stay on 1.22.1 (safe).** Mark the Snyk finding as not affected, or ignore it with an expiry date, noting that
   `GitIdentifiers` isn't used and the upgrade is blocked by the SAML bug. Revisit when Shibboleth replaces its
   decoder, or when a commons-codec 1.23.1 or a Spring Boot update changes things.
2. **Experiment with 1.23.0 plus the whitespace setting.** Needs live SAML testing before merging (below).

If Renovate opens a 1.23.0 PR while we stay on 1.22.1, add a `packageRules` entry in `renovate.json5` holding
`commons-codec` at 1.22.x, with a comment linking the Spring Boot issue.

## Experiment currently on branch `renovate/commons-codec` (uncommitted)

- `pom.xml`: `<commons-codec.version>1.23.0</commons-codec.version>` overrides the Spring Boot BOM.
- `openaev-api/src/main/java/io/openaev/App.java`: `application()` sets
  `net.shibboleth.shared.codec.base64.sanitizeWhitespace=true` before Spring starts.
- `mvn dependency:tree` resolves `commons-codec:1.23.0` and `shib-support:9.3.0`. No SAML login or tests have been
  run yet.

### What to test

- Startup with a SAML provider configured (the failure is a `CertificateException` / "Strict decoding: ..." while
  building the relying-party registrations).
- An IdP whose metadata is given by URL, and one whose metadata is inline: the certificate formatting differs.
- A full SAML login.
- Spring Boot's `Saml2RelyingPartyAutoConfigurationTests`, which failed with 1.23.0 before the block.

### Caveats

- The whitespace setting comes from the Shibboleth fix for JSSH-84, taken from the Spring Boot thread and not tested
  against 1.23.0. The thread says there was no workaround on Spring Security's managed OpenSAML 5.2.3. This project
  overrides OpenSAML to 5.3.0, which is why it might work here.
- The setting is only in `application()`. Entry points that bypass it (some test setups) won't have the fix.
- If SAML login still fails, revert both edits and take option 1.
