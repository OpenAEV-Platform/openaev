package io.openaev.rest.settings;

import lombok.Getter;

/*
 * Currently available feature flags.
 *
 * Each option here designates a feature that is disabled by default.
 * Adding any of these flags to the `enabled_dev_features` configuration
 * key will enable the corresponding feature.
 * Over time, features that are hidden by these flags will be enabled globally
 * and their corresponding flag will be removed from this enum.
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
  CREDENTIAL_ASSET("CREDENTIAL_ASSET"),
  MARKING("MARKING"),
  RATE_LIMITING("RATE_LIMITING"),
  BULK_SNAPSHOT_EXPORT("BULK_SNAPSHOT_EXPORT"),
  XTM_HUB_NEWS_FEED("XTM_HUB_NEWS_FEED"),
  LOGGING_EXPECTATION("LOGGING_EXPECTATION"),
  CATALOG("CATALOG"),
  EXPLORATION_GRAPH("EXPLORATION_GRAPH"),
  // The cross-product counterparts (the XTM One emblem and its surface): the /xtm routes and every
  // outbound counterpart call. Separate from EXPLORATION_GRAPH (Sam, 23 Nov 2026).
  XTM_COUNTERPARTS("XTM_COUNTERPARTS"),
  // Disposable labs: running an atomic testing on lab VMs, from the launch dialog to the VMs it
  // creates and deletes. The only switch of the feature.
  LAB("LAB");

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
