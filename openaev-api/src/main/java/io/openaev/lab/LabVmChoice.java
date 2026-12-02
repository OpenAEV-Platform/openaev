package io.openaev.lab;

import io.openaev.database.model.Endpoint;
import java.util.List;
import java.util.Set;

/**
 * What the launch dialog offers for an atomic testing: the lab VMs of its payload's platforms,
 * those an open run holds, and the VMs a dry run would create against the quota.
 */
public record LabVmChoice(
    List<Endpoint> labVms,
    Set<String> busyAssetIds,
    List<Endpoint.PLATFORM_TYPE> disposablePlatforms,
    int runningVms,
    int maxVms) {}
