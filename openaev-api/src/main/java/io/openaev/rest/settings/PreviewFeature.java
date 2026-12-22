package io.openaev.rest.settings;

import lombok.Getter;

/*
 * Currently available feature flags.
 *
 * Each option here designates a feature that is disabled by default.
 * Adding any of these flags to the `enabled_dev_features` configuration
 * key will enable the corresponding feature.
 * Over time, features that are hidden by these flags will be enabled globally
 * and their corresponding flag will be removed from this enum. A removed flag still
 * listed in the configuration is ignored (PlatformSettingsService), so an instance
 * keeps starting after the upgrade.
 */
@Getter
public enum PreviewFeature {
  // Reserved for internal use.
  _RESERVED("_RESERVED"),
  FEATURE_FLAG_ALL("*"),
  STIX_SECURITY_COVERAGE_FOR_VULNERABILITIES("STIX_SECURITY_COVERAGE_FOR_VULNERABILITIES"),
  TENANT_FIELDS_FOR_SECURITY_COVERAGE("TENANT_FIELDS_FOR_SECURITY_COVERAGE"),
  LEGACY_INGESTION_EXECUTION_TRACE("LEGACY_INGESTION_EXECUTION_TRACE"),
  OPENAEV_TRIALS_XTMHUB("OPENAEV_TRIALS_XTMHUB"),
  MARKING("MARKING"),
  BULK_SNAPSHOT_EXPORT("BULK_SNAPSHOT_EXPORT"),
  LOGGING_EXPECTATION("LOGGING_EXPECTATION"),
  // The cross-product counterparts (the XTM One emblem and its surface): the /xtm routes and every
  // outbound counterpart call. Off by default.
  XTM_COUNTERPARTS("XTM_COUNTERPARTS"),
  // Remediations (how to fix the weakness an action exploits) and mitigations (how to reduce the
  // risk while it exists).
  MITIGATION_REMEDIATION("MITIGATION_REMEDIATION"),
  OCTI_APPROVAL_SCENARIO_PROCESS("OCTI_APPROVAL_SCENARIO_PROCESS");

  private final String value;

  PreviewFeature(String value) {
    this.value = value;
  }

  public static PreviewFeature fromStringIgnoreCase(String str) {
    for (PreviewFeature feature : PreviewFeature.values()) {
      if (feature.getValue().equalsIgnoreCase(str)) {
        return feature;
      }
    }
    throw new IllegalArgumentException("No preview feature found with name " + str);
  }
}
