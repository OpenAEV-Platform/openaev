package io.openaev.rest.payload;

import static io.openaev.database.model.Payload.PAYLOAD_EXECUTION_ARCH.arm64;
import static io.openaev.database.model.Payload.PAYLOAD_EXECUTION_ARCH.x86_64;
import static io.openaev.utils.JsonUtils.safeArray;
import static io.openaev.utils.StringUtils.duplicateString;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.*;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.payload.form.PayloadCreateInput;
import io.openaev.rest.payload.form.PayloadUpdateInput;
import io.openaev.rest.payload.form.PayloadUpsertInput;
import io.openaev.rest.payload.output_parser.OutputParserService;
import jakarta.validation.constraints.NotNull;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Slf4j
@RequiredArgsConstructor
@Component
public class PayloadUtils {

  private final EnterpriseEditionService enterpriseEditionService;
  private final LicenseCacheManager licenseCacheManager;
  private final OutputParserService outputParserService;
  private final DetectionRemediationUtils detectionRemediationUtils;
  private final DocumentService documentService;

  public static PayloadCreateInput buildPayload(@NotNull final JsonNode payloadNode) {
    PayloadCreateInput payloadCreateInput = new PayloadCreateInput();
    payloadCreateInput.setType(payloadNode.get("payload_type").textValue());
    payloadCreateInput.setName(payloadNode.get("payload_name").textValue());
    payloadCreateInput.setSource(
        Payload.PAYLOAD_SOURCE.valueOf(payloadNode.get("payload_source").textValue()));
    payloadCreateInput.setStatus(
        Payload.PAYLOAD_STATUS.valueOf(payloadNode.get("payload_status").textValue()));

    ArrayNode platformsNode = safeArray(payloadNode, "payload_platforms");
    Endpoint.PLATFORM_TYPE[] platforms = new Endpoint.PLATFORM_TYPE[platformsNode.size()];
    for (int i = 0; i < platformsNode.size(); i++) {
      platforms[i] = Endpoint.PLATFORM_TYPE.valueOf(platformsNode.get(i).textValue());
    }
    payloadCreateInput.setPlatforms(platforms);
    ArrayNode expectationsNode = safeArray(payloadNode, "payload_expectations");
    BaseInjectExpectation.EXPECTATION_TYPE[] expectationTypes =
        new BaseInjectExpectation.EXPECTATION_TYPE[expectationsNode.size()];
    for (int i = 0; i < expectationsNode.size(); i++) {
      expectationTypes[i] =
          BaseInjectExpectation.EXPECTATION_TYPE.valueOf(expectationsNode.get(i).textValue());
    }
    payloadCreateInput.setExpectations(expectationTypes);

    // Runtime fields present in exports that must survive a recreation: elevation controls
    // privileged execution and the expected security platform map drives which collectors are
    // pre-seeded for prevention/detection expectations.
    if (payloadNode.has("payload_elevation_required")) {
      payloadCreateInput.setElevationRequired(
          payloadNode.get("payload_elevation_required").asBoolean(false));
    }
    JsonNode expectedPlatformsNode = payloadNode.get("payload_expected_security_platforms");
    if (expectedPlatformsNode != null && expectedPlatformsNode.isObject()) {
      Map<BaseInjectExpectation.EXPECTATION_TYPE, List<SecurityPlatform.SECURITY_PLATFORM_TYPE>>
          expectedSecurityPlatforms = new HashMap<>();
      expectedPlatformsNode
          .fields()
          .forEachRemaining(
              entry -> {
                if (entry.getValue() == null || !entry.getValue().isArray()) {
                  return;
                }
                List<SecurityPlatform.SECURITY_PLATFORM_TYPE> platformTypes = new ArrayList<>();
                entry
                    .getValue()
                    .forEach(
                        value -> {
                          if (value != null && value.isTextual()) {
                            platformTypes.add(
                                SecurityPlatform.SECURITY_PLATFORM_TYPE.valueOf(value.asText()));
                          }
                        });
                expectedSecurityPlatforms.put(
                    BaseInjectExpectation.EXPECTATION_TYPE.valueOf(entry.getKey()), platformTypes);
              });
      payloadCreateInput.setExpectedSecurityPlatforms(expectedSecurityPlatforms);
    }

    if (payloadNode.has("payload_description")) {
      payloadCreateInput.setDescription(payloadNode.get("payload_description").textValue());
    }
    if (payloadNode.has("command_executor")) {
      payloadCreateInput.setExecutor(payloadNode.get("command_executor").textValue());
    }
    if (payloadNode.has("command_content")) {
      payloadCreateInput.setContent(payloadNode.get("command_content").textValue());
    }
    if (payloadNode.has("payload_execution_arch")) {
      payloadCreateInput.setExecutionArch(
          Payload.PAYLOAD_EXECUTION_ARCH.valueOf(
              (payloadNode.get("payload_execution_arch").textValue())));
    }
    if (payloadNode.has("executable_file")) {
      payloadCreateInput.setExecutableFile(payloadNode.get("executable_file").textValue());
    }
    if (payloadNode.has("file_drop_file")) {
      payloadCreateInput.setFileDropFile(payloadNode.get("file_drop_file").textValue());
    }
    if (payloadNode.has("dns_resolution_hostname")) {
      payloadCreateInput.setHostname(payloadNode.get("dns_resolution_hostname").textValue());
    }

    List<PayloadArgument> arguments = new ArrayList<>();
    for (JsonNode argumentNode : safeArray(payloadNode, "payload_arguments")) {
      PayloadArgument argument = new PayloadArgument();
      argument.setType(PrimitiveType.fromLabel(argumentNode.get("type").textValue()));
      argument.setKey(argumentNode.get("key").textValue());
      argument.setDefaultValue(argumentNode.get("default_value").textValue());
      argument.setDescription(argumentNode.get("description").textValue());
      JsonNode separatorNode = argumentNode.get("separator");
      if (separatorNode != null && !separatorNode.isNull()) {
        argument.setSeparator(separatorNode.textValue());
      }
      arguments.add(argument);
    }
    payloadCreateInput.setArguments(arguments);

    List<PayloadPrerequisite> prerequisites = new ArrayList<>();
    for (JsonNode prerequisiteNode : safeArray(payloadNode, "payload_prerequisites")) {
      PayloadPrerequisite prerequisite = new PayloadPrerequisite();
      prerequisite.setExecutor(prerequisiteNode.get("executor").textValue());
      prerequisite.setGetCommand(prerequisiteNode.get("get_command").textValue());
      prerequisite.setCheckCommand(prerequisiteNode.get("check_command").textValue());
      prerequisite.setDescription(prerequisiteNode.get("description").textValue());
      prerequisites.add(prerequisite);
    }
    payloadCreateInput.setPrerequisites(prerequisites);

    if (payloadNode.has("payload_cleanup_executor")) {
      payloadCreateInput.setCleanupExecutor(
          payloadNode.get("payload_cleanup_executor").textValue());
    }
    if (payloadNode.has("payload_cleanup_command")) {
      payloadCreateInput.setCleanupCommand(payloadNode.get("payload_cleanup_command").textValue());
    }

    return payloadCreateInput;
  }

  public static void validateArchitecture(String payloadType, Payload.PAYLOAD_EXECUTION_ARCH arch) {
    if (arch == null) {
      throw new BadRequestException("Payload architecture cannot be null.");
    }
    if (Executable.EXECUTABLE_TYPE.equals(payloadType) && (arch != x86_64 && arch != arm64)) {
      throw new BadRequestException("Executable architecture must be x86_64 or arm64.");
    }
  }

  public <T extends Payload> void duplicateCommonProperties(
      @NotNull final T origin, @NotNull T duplicate) {
    BeanUtils.copyProperties(
        origin,
        duplicate,
        "outputParsers",
        "tags",
        "attackPatterns",
        "domains",
        "arguments",
        "prerequisites",
        "detectionRemediations",
        "grants",
        "author",
        "authorUser",
        "authorOrganization",
        "identity",
        "externalId",
        "source",
        "collectorType",
        "version",
        "base",
        "revoked",
        // Payload approval: a copy is a new write, decided by whoever writes it.
        "approvalStatus",
        "lastModifiedBy");
    duplicate.setAuthor(origin.getAuthor() == null ? null : origin.getAuthor().copy());
    duplicate.setId(null);
    duplicate.setName(duplicateString(origin.getName()));
    duplicate.setExternalId(null);
    duplicate.setArguments(
        Optional.ofNullable(origin.getArguments()).map(ArrayList::new).orElseGet(ArrayList::new));
    duplicate.setPrerequisites(
        Optional.ofNullable(origin.getPrerequisites())
            .map(ArrayList::new)
            .orElseGet(ArrayList::new));
    duplicate.setCollectorType(null);
    duplicate.setSource(Payload.PAYLOAD_SOURCE.MANUAL);
    duplicate.setStatus(Payload.PAYLOAD_STATUS.UNVERIFIED);
    outputParserService.copyOutputParsersFromEntity(origin.getOutputParsers(), duplicate);

    if (enterpriseEditionService.isLicenseActive(licenseCacheManager.getEnterpriseEditionInfo())) {
      detectionRemediationUtils.copy(origin.getDetectionRemediations(), duplicate, false);
    }

    // Copy grants (each one needs to be a fully new object)
    List<Grant> grantCopies =
        origin.getGrants().stream()
            .map(
                grant -> {
                  Grant copy = new Grant();
                  copy.setName(grant.getName());
                  copy.setGroup(grant.getGroup());
                  copy.setGrantResourceType(grant.getGrantResourceType());
                  return copy;
                })
            .collect(Collectors.toList());
    duplicate.setGrants(grantCopies);
  }

  /**
   * Deduplicates payload arguments by key (first occurrence wins) and drops identical
   * prerequisites. Some collectors (e.g. Atomic Red Team) historically sent the same argument
   * several times, and each duplicate became a duplicated field in the generated injector contract.
   */
  private static void dedupeArgumentsAndPrerequisites(Payload target) {
    if (target.getArguments() != null) {
      Map<String, PayloadArgument> argumentsByKey = new LinkedHashMap<>();
      target
          .getArguments()
          .forEach(argument -> argumentsByKey.putIfAbsent(argument.getKey(), argument));
      target.setArguments(new ArrayList<>(argumentsByKey.values()));
    } else {
      target.setArguments(new ArrayList<>());
    }
    if (target.getPrerequisites() != null) {
      target.setPrerequisites(new ArrayList<>(new LinkedHashSet<>(target.getPrerequisites())));
    } else {
      target.setPrerequisites(new ArrayList<>());
    }
  }

  /**
   * Refuses a Document-type argument whose default value names a document outside {@code tenantId}:
   * an id of another tenant is treated like an unknown id, the same as the payload's own executable
   * or file-drop document.
   */
  public void validateDocumentArguments(Payload payload, String tenantId) {
    validateDocumentArguments(payload.getArguments(), List.of(), tenantId);
  }

  /**
   * Same check for an update or an upsert, on the request's own arguments: a default equal to the
   * one stored under the same key is not checked again, since a document used as a default can be
   * deleted later and an unrelated edit resends it. Call it BEFORE {@link #copyProperties}, which
   * sets the arguments straight onto the managed entity, so a refusal afterward would still leave
   * Hibernate holding the value to flush.
   */
  public void validateDocumentArguments(
      List<PayloadArgument> requested, List<PayloadArgument> stored, String tenantId) {
    if (requested == null) {
      return;
    }
    // Both lists go through the first-key-wins rule of copyProperties before the type and the
    // default are read: a shadowed argument is not the one stored or sent.
    Map<String, String> storedDefaults = new HashMap<>();
    effectiveArgumentsByKey(stored).stream()
        .filter(argument -> PrimitiveType.Document == argument.getType())
        .forEach(argument -> storedDefaults.put(argument.getKey(), argument.getDefaultValue()));
    effectiveArgumentsByKey(requested).stream()
        .filter(argument -> PrimitiveType.Document == argument.getType())
        .filter(argument -> StringUtils.hasText(argument.getDefaultValue()))
        .filter(
            argument -> !argument.getDefaultValue().equals(storedDefaults.get(argument.getKey())))
        .forEach(
            argument -> documentService.documentInTenant(argument.getDefaultValue(), tenantId));
  }

  private static Collection<PayloadArgument> effectiveArgumentsByKey(
      List<PayloadArgument> arguments) {
    Map<String, PayloadArgument> byKey = new LinkedHashMap<>();
    if (arguments != null) {
      arguments.forEach(argument -> byKey.putIfAbsent(argument.getKey(), argument));
    }
    return byKey.values();
  }

  public Payload copyProperties(PayloadCreateInput payloadInput, Payload target) {
    if (payloadInput == null) {
      throw new IllegalArgumentException("Input payload cannot be null");
    }
    BeanUtils.copyProperties(
        payloadInput,
        target,
        "outputParsers",
        "tags",
        "attackPatterns",
        "detectionRemediations",
        "domains");

    dedupeArgumentsAndPrerequisites(target);
    outputParserService.copyOutputParsersFromInput(payloadInput.getOutputParsers(), target);
    detectionRemediationUtils.copy(payloadInput.getDetectionRemediations(), target, false);
    return target;
  }

  public Payload copyProperties(PayloadUpdateInput payloadInput, Payload target) {
    if (payloadInput == null) {
      throw new IllegalArgumentException("Input payload cannot be null");
    }

    BeanUtils.copyProperties(
        payloadInput,
        target,
        "outputParsers",
        "tags",
        "attackPatterns",
        "detectionRemediations",
        "domains");

    dedupeArgumentsAndPrerequisites(target);
    outputParserService.copyOutputParsersFromInput((payloadInput).getOutputParsers(), target);
    detectionRemediationUtils.copy((payloadInput).getDetectionRemediations(), target, true);
    String tenantId = target.getTenant().getId();
    if (target instanceof Executable executable) {
      executable.setExecutableFile(
          documentService.documentInTenant(payloadInput.getExecutableFile(), tenantId));
    } else if (target instanceof FileDrop fileDrop) {
      fileDrop.setFileDropFile(
          documentService.documentInTenant(payloadInput.getFileDropFile(), tenantId));
    }
    return target;
  }

  public Payload copyProperties(
      PayloadUpsertInput payloadInput,
      Payload target,
      boolean copyId) { // false if create, true if update
    if (payloadInput == null) {
      throw new IllegalArgumentException("Input payload cannot be null");
    }

    BeanUtils.copyProperties(
        payloadInput,
        target,
        "outputParsers",
        "tags",
        "attackPatterns",
        "detectionRemediations",
        "domains");

    dedupeArgumentsAndPrerequisites(target);
    outputParserService.copyOutputParsersFromInput(payloadInput.getOutputParsers(), target);
    detectionRemediationUtils.copy(payloadInput.getDetectionRemediations(), target, copyId);
    return target;
  }
}
