package io.openaev.lab;

import io.openaev.database.model.CloudProvider;
import java.util.Set;

/**
 * How the person described a lab VM when installing it: what its endpoint shows once the agent has
 * registered. {@code provider} is the one the person picked, kept as the endpoint's label; the VM
 * itself always runs on the platform's lab provider.
 */
public record LabVmDetails(
    String name,
    String description,
    String provider,
    CloudProvider cloudProvider,
    String template,
    Set<String> tagIds) {}
