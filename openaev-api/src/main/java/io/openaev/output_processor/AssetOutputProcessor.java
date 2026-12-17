package io.openaev.output_processor;

import static io.openaev.database.model.AssetType.Values.ENDPOINT_TYPE;
import static io.openaev.database.model.AssetType.Values.SECURITY_PLATFORM_TYPE;

import com.fasterxml.jackson.databind.JsonNode;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.rest.asset.endpoint.form.EndpointInput;
import io.openaev.rest.inject.service.ContractOutputContext;
import io.openaev.rest.inject.service.ExecutionProcessingContext;
import io.openaev.rest.tag.TagService;
import io.openaev.service.EndpointService;
import io.openaev.service.asset.AssetDiscoveryMarker;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class AssetOutputProcessor extends AbstractOutputProcessor {

  private static final String NAME = "name";
  private static final String TYPE = "type";
  private static final String DESCRIPTION = "description";
  private static final String EXTERNAL_REFERENCE = "external_reference";
  private static final String TAGS = "tags";
  private static final String EXTENDED_ATTRIBUTES = "extended_attributes";
  private static final String PLATFORM = "platform";
  private static final String ARCH = "arch";
  private static final String IP_ADDRESSES = "ip_addresses";
  private static final String HOSTNAME = "hostname";
  private static final String MAC_ADDRESSES = "mac_addresses";
  private static final String END_OF_LIFE = "end_of_life";
  private final EndpointService endpointService;
  private final TagService tagService;
  private final AssetDiscoveryMarker assetDiscoveryMarker;

  public AssetOutputProcessor(
      EndpointService endpointService,
      TagService tagService,
      AssetDiscoveryMarker assetDiscoveryMarker) {
    super(
        ContractOutputType.Asset,
        ContractOutputTechnicalType.Object,
        List.of(
            new ContractOutputField(NAME, ContractOutputTechnicalType.Text, true),
            new ContractOutputField(TYPE, ContractOutputTechnicalType.Text, true),
            new ContractOutputField(DESCRIPTION, ContractOutputTechnicalType.Text, false),
            new ContractOutputField(EXTERNAL_REFERENCE, ContractOutputTechnicalType.Text, true),
            new ContractOutputField(TAGS, ContractOutputTechnicalType.Text, true),
            new ContractOutputField(
                EXTENDED_ATTRIBUTES, ContractOutputTechnicalType.Object, true)));
    this.endpointService = endpointService;
    this.tagService = tagService;
    this.assetDiscoveryMarker = assetDiscoveryMarker;
  }

  @Override
  public boolean validate(JsonNode jsonNode) {
    if (!jsonNode.hasNonNull(NAME)
        || !jsonNode.hasNonNull(TYPE)
        || !jsonNode.hasNonNull(EXTERNAL_REFERENCE)) {
      return false;
    }
    String type = jsonNode.path(TYPE).asText();
    return switch (type) {
      case ENDPOINT_TYPE -> validateEndpoint(jsonNode.path(EXTENDED_ATTRIBUTES));
      case SECURITY_PLATFORM_TYPE -> true;
      default -> false;
    };
  }

  private boolean validateEndpoint(JsonNode extended) {
    return extended.hasNonNull(PLATFORM) && extended.hasNonNull(ARCH);
  }

  @Override
  public void process(
      ExecutionProcessingContext executionContext,
      ContractOutputContext contractOutputContext,
      JsonNode structuredOutputNode) {
    if (!structuredOutputNode.isArray()) {
      log.warn(
          "Expected an array node for asset output, got: {}", structuredOutputNode.getNodeType());
      return;
    }
    String tenantId = executionContext.inject().getTenant().getId();
    List<EndpointInput> endpoints = new ArrayList<>();
    for (JsonNode assetNode : structuredOutputNode) {
      if (!validate(assetNode)) {
        log.warn("Invalid asset node, skipping: {}", assetNode);
        continue;
      }
      String type = assetNode.path(TYPE).asText();
      switch (type) {
        case ENDPOINT_TYPE -> endpoints.add(buildEndpointInput(assetNode, tenantId));
        case SECURITY_PLATFORM_TYPE -> log.info("SecurityPlatform not yet supported, skipping");
      }
    }
    if (endpoints.isEmpty()) {
      return;
    }
    // Every host of this output is locked up front, in one order, so two callbacks reporting the
    // same hosts in a different order cannot deadlock on each other's creation locks.
    endpointService.lockEndpointCreations(endpoints, tenantId);
    endpoints.forEach(input -> processEndpoint(input, tenantId));
  }

  /**
   * Processes a single endpoint asset. Creates the endpoint if it does not already exist.
   *
   * <p>Runs with the creation lock of the host held (taken by {@link #process}), so two callbacks
   * reporting the same host at once (two discovery injects of a simulation, #10306) create it once:
   * the second one waits for the first one's transaction and finds its endpoint.
   *
   * @param input the endpoint built from the asset node
   * @param tenantId the tenant of the inject being processed
   */
  private void processEndpoint(EndpointInput input, String tenantId) {
    Optional<Endpoint> existing = endpointService.findExistingEndpoint(input, tenantId);
    if (existing.isPresent()) {
      log.info("Endpoint already exists: {} (id={})", input.getName(), existing.get().getId());
      return;
    }
    // An endpoint an inject output brings in is a discovery: tagged when the tenant opted in.
    assetDiscoveryMarker.markDiscovered(input, tenantId);
    Endpoint created = endpointService.createEndpoint(input, tenantId);
    log.info("Created endpoint: {} (id={})", input.getName(), created.getId());
  }

  /**
   * Builds an EndpointInput object from a JSON asset node, extracting all relevant fields.
   *
   * @param assetNode The JSON node representing the endpoint asset
   * @return EndpointInput populated with asset data
   */
  private EndpointInput buildEndpointInput(JsonNode assetNode, String tenantId) {
    JsonNode extended = assetNode.path(EXTENDED_ATTRIBUTES);

    EndpointInput input = new EndpointInput();

    // AssetInput fields
    input.setName(assetNode.path(NAME).asText());
    input.setDescription(assetNode.path(DESCRIPTION).asText());
    String external = assetNode.path(EXTERNAL_REFERENCE).asText();
    input.setExternalReference(external.isEmpty() ? null : external);

    // Tags
    Set<String> tagNames = new HashSet<>();
    for (JsonNode tag : assetNode.path(TAGS)) {
      tagNames.add(tag.asText());
    }
    input.setTagIds(
        tagService.findOrCreateTagsFromNames(TxCtx.forTenant(tenantId), tagNames).stream()
            .map(Tag::getId)
            .toList());

    // Platform and arch
    input.setPlatform(Endpoint.PLATFORM_TYPE.fromString(extended.path(PLATFORM).asText()));
    input.setArch(Endpoint.PLATFORM_ARCH.fromString(extended.path(ARCH).asText()));

    // IPs
    JsonNode ipNode = extended.path(IP_ADDRESSES);
    input.setIps(toStringArray(ipNode));

    // Hostname
    String hostname = extended.path(HOSTNAME).asText();
    input.setHostname(hostname);

    // MAC addresses
    JsonNode macNode = extended.path(MAC_ADDRESSES);
    input.setMacAddresses(toStringArray(macNode));

    // EoL
    input.setEol(extended.path(END_OF_LIFE).asBoolean(false));

    return input;
  }

  private String[] toStringArray(JsonNode node) {
    if (node.isArray()) {
      List<String> values = new ArrayList<>();
      node.forEach(n -> values.add(n.asText()));
      return values.toArray(new String[0]);
    }

    if (!node.isMissingNode() && !node.isNull()) {
      return new String[] {node.asText()};
    }

    return new String[0];
  }
}
