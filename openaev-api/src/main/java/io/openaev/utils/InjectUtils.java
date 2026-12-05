package io.openaev.utils;

import static io.openaev.database.model.Command.COMMAND_TYPE;
import static io.openaev.database.model.DnsResolution.DNS_RESOLUTION_TYPE;
import static io.openaev.database.model.Executable.EXECUTABLE_TYPE;
import static io.openaev.database.model.FileDrop.FILE_DROP_TYPE;
import static io.openaev.database.model.NetworkTraffic.NETWORK_TRAFFIC_TYPE;
import static io.openaev.utils.ExpectationUtils.isAssetExpectation;
import static io.openaev.utils.ExpectationUtils.isAssetGroupExpectation;
import static java.util.Collections.emptyList;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.*;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.helper.ObjectMapperHelper;
import io.openaev.rest.exception.ElementNotFoundException;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Component;

/**
 * Component providing utility methods for inject operations.
 *
 * <p>Handles payload extraction, expectation filtering, row validation for imports, and inject
 * duplication. This component is central to inject processing workflows including execution,
 * import, and cloning operations.
 *
 * @see io.openaev.database.model.Inject
 * @see io.openaev.database.model.StatusPayload
 */
@RequiredArgsConstructor
@Component
@Slf4j
public class InjectUtils {

  private final InjectorRepository injectorRepository;

  /**
   * Resolves the {@link Injector} for an inject being created or updated, in the tenant of its
   * contract.
   *
   * <p>If {@code injectorId} is provided (non-blank), it is looked up by ID. Otherwise, the
   * injector is auto-resolved from the contract's first linked injector (single-instance fallback).
   *
   * <p>Injectors have a composite key and built-in ids repeat across tenants, so the lookup names a
   * tenant: the contract's, which is the one the inject is written in. A contract with no tenant
   * resolves no injector.
   *
   * @param injectorId explicit injector ID from the input (may be null/blank)
   * @param injectorContract the contract associated with the inject
   * @return the resolved Injector, or {@code null} if no contract is provided
   * @throws ElementNotFoundException if the explicit injector ID does not exist in the tenant of
   *     the contract
   */
  public Injector resolveInjector(
      @Nullable String injectorId, @Nullable InjectorContract injectorContract) {
    String tenantId =
        injectorContract != null && injectorContract.getTenant() != null
            ? injectorContract.getTenant().getId()
            : null;
    if (StringUtils.isNotBlank(injectorId)) {
      if (tenantId == null) {
        throw new ElementNotFoundException("Injector not found with id: " + injectorId);
      }
      return resolveInjectorInTenant(injectorId, tenantId);
    }
    // Auto-resolve from linked injectors (single-instance fallback)
    if (injectorContract != null
        && injectorContract.getInjectors() != null
        && !injectorContract.getInjectors().isEmpty()) {
      return injectorContract.getInjectors().getFirst();
    }
    if (tenantId != null) {
      return injectorRepository
          .findFirstByContractsCompositeIdIdAndTenantId(injectorContract.getId(), tenantId)
          .orElse(null);
    }
    return null;
  }

  /**
   * Resolves an explicit injector id in {@code tenantId}, for a caller that has no contract to take
   * the tenant from.
   *
   * @throws ElementNotFoundException if the injector does not exist in that tenant
   */
  public Injector resolveInjectorInTenant(String injectorId, String tenantId) {
    return injectorRepository
        .findByIdAndTenantId(injectorId, tenantId)
        .orElseThrow(
            () -> new ElementNotFoundException("Injector not found with id: " + injectorId));
  }

  /**
   * Extracts the payload information from an inject.
   *
   * <p>Determines the appropriate payload based on the inject's execution status or injector
   * contract. Supports multiple payload types including:
   *
   * <ul>
   *   <li>Command payloads (shell commands)
   *   <li>Executable payloads (binary files)
   *   <li>File drop payloads (file deployment)
   *   <li>DNS resolution payloads (DNS queries)
   *   <li>Network traffic payloads (network operations)
   * </ul>
   *
   * <p>If the inject has been executed, returns the saved payload output. Otherwise, constructs the
   * payload from the injector contract configuration.
   *
   * @param inject the inject to extract payload from
   * @return the status payload, or {@code null} if no payload can be determined
   */
  public StatusPayload getStatusPayloadFromInject(final Inject inject) {
    if (inject == null) {
      return null;
    }

    if (inject.getStatus().isPresent() && inject.getStatus().get().getPayloadOutput() != null) {
      // Commands lines saved because inject has been executed
      return inject.getStatus().get().getPayloadOutput();
    }

    InjectorContract injectorContract = inject.getInjectorContract().orElse(null);

    if (injectorContract == null || inject.getInjectorContract().get().getPayload() == null) {
      return null;
    }

    Payload payload = injectorContract.getPayload();

    if (COMMAND_TYPE.equals(injectorContract.getPayload().getType())) {
      // Inject has a command payload
      Command payloadCommand = (Command) Hibernate.unproxy(payload);
      PayloadCommandBlock payloadCommandBlock =
          new PayloadCommandBlock(payloadCommand.getExecutor(), payloadCommand.getContent(), null);
      if (payloadCommand.getCleanupCommand() != null) {
        payloadCommandBlock.setCleanupCommand(List.of(payloadCommand.getCleanupCommand()));
      }
      return new StatusPayload(
          payloadCommand.getName(),
          payloadCommand.getDescription(),
          COMMAND_TYPE,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          payloadCommand.getExternalId(),
          payloadCommand.getPrerequisites(),
          payloadCommand.getArguments(),
          List.of(payloadCommandBlock),
          payloadCommand.getCleanupExecutor());
    }
    if (EXECUTABLE_TYPE.equals(injectorContract.getPayload().getType())) {
      // Inject has a command payload
      Executable payloadExecutable = (Executable) Hibernate.unproxy(payload);
      return new StatusPayload(
          payloadExecutable.getName(),
          payloadExecutable.getDescription(),
          EXECUTABLE_TYPE,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          payloadExecutable.getExecutableFile(),
          null,
          null,
          null,
          emptyList(),
          null);
    }
    if (FILE_DROP_TYPE.equals(injectorContract.getPayload().getType())) {
      // Inject has a command payload
      FileDrop payloadFileDrop = (FileDrop) Hibernate.unproxy(payload);
      return new StatusPayload(
          payloadFileDrop.getName(),
          payloadFileDrop.getDescription(),
          FILE_DROP_TYPE,
          null,
          null,
          null,
          null,
          null,
          null,
          payloadFileDrop.getFileDropFile(),
          null,
          null,
          null,
          null,
          emptyList(),
          null);
    }
    if (DNS_RESOLUTION_TYPE.equals(injectorContract.getPayload().getType())) {
      // Inject has a command payload
      DnsResolution payloadDnsResolution = (DnsResolution) Hibernate.unproxy(payload);
      return new StatusPayload(
          payloadDnsResolution.getName(),
          payloadDnsResolution.getDescription(),
          DNS_RESOLUTION_TYPE,
          null,
          null,
          null,
          null,
          null,
          payloadDnsResolution.getHostname(),
          null,
          null,
          null,
          null,
          null,
          emptyList(),
          null);
    }
    if (NETWORK_TRAFFIC_TYPE.equals(injectorContract.getPayload().getType())) {
      // Inject has a command payload
      NetworkTraffic payloadNetworkTraffic = (NetworkTraffic) Hibernate.unproxy(payload);
      return new StatusPayload(
          payloadNetworkTraffic.getName(),
          payloadNetworkTraffic.getDescription(),
          NETWORK_TRAFFIC_TYPE,
          payloadNetworkTraffic.getProtocol(),
          payloadNetworkTraffic.getPortDst(),
          payloadNetworkTraffic.getPortSrc(),
          payloadNetworkTraffic.getIpDst(),
          payloadNetworkTraffic.getIpSrc(),
          null,
          null,
          null,
          null,
          null,
          null,
          emptyList(),
          null);
    }

    return null;
  }

  /**
   * Retrieves the primary expectations from an inject.
   *
   * <p>Primary expectations are those directly associated with the inject's targets (teams, assets,
   * or asset groups). This filters out derived or secondary expectations that may exist for
   * sub-targets.
   *
   * @param inject the inject to get expectations from
   * @return a list of expectations matching the inject's direct targets
   */
  public List<BaseInjectExpectation> getPrimaryExpectations(Inject inject) {
    List<String> firstIds = new ArrayList<>();

    firstIds.addAll(inject.getTeams().stream().map(Team::getId).toList());
    firstIds.addAll(inject.getAssets().stream().map(Asset::getId).toList());
    firstIds.addAll(inject.getAssetGroups().stream().map(AssetGroup::getId).toList());

    // Reject expectations if none of the team, asset, or assetGroup IDs exist in firstIds
    return inject.getExpectations().stream()
        .filter(
            expectation -> {
              // A player targeted outside of any team (chaining scope player) is its own leaf
              boolean teamMatch =
                  expectation instanceof TableTopInjectExpectation tableTopInjectExpectation
                      && (tableTopInjectExpectation.getTeam() != null
                          ? firstIds.contains(tableTopInjectExpectation.getTeam().getId())
                          : tableTopInjectExpectation.getUser() != null);
              boolean assetMatch =
                  expectation instanceof TechnicalInjectExpectation technicalInjectExpectation
                      && isAssetExpectation(technicalInjectExpectation)
                      && firstIds.contains(technicalInjectExpectation.getAsset().getId());
              boolean assetGroupMatch =
                  expectation instanceof TechnicalInjectExpectation technicalInjectExpectation
                      && isAssetGroupExpectation(technicalInjectExpectation)
                      && firstIds.contains(technicalInjectExpectation.getAssetGroup().getId());
              return teamMatch || assetMatch || assetGroupMatch;
            })
        .collect(Collectors.toList());
  }

  /** The injector of the inject, or the first one of its contract for old injects without one. */
  public static Injector injectorOf(Inject inject) {
    if (inject.getInjector() != null) {
      return inject.getInjector();
    }
    return inject
        .getInjectorContract()
        .map(InjectorContract::getFirstInjector)
        .orElseThrow(() -> new UnsupportedOperationException("Inject does not have a contract"));
  }

  /**
   * Checks if an Excel row is empty or contains only blank cells.
   *
   * <p>Used during XLS import operations to skip empty rows. A row is considered empty if:
   *
   * <ul>
   *   <li>The row is null
   *   <li>The row has no cells
   *   <li>All cells are blank or contain only whitespace
   * </ul>
   *
   * @param row the Excel row to check
   * @return {@code true} if the row is empty, {@code false} otherwise
   */
  public static boolean checkIfRowIsEmpty(Row row) {
    if (row == null) {
      return true;
    }
    if (row.getLastCellNum() <= 0) {
      return true;
    }
    for (int cellNum = row.getFirstCellNum(); cellNum < row.getLastCellNum(); cellNum++) {
      Cell cell = row.getCell(cellNum);
      if (cell != null
          && cell.getCellType() != CellType.BLANK
          && StringUtils.isNotBlank(cell.toString())) {
        return false;
      }
    }
    return true;
  }

  /** Shared ObjectMapper instance for JSON processing in inject duplication. */
  private static final ObjectMapper STATIC_MAPPER = ObjectMapperHelper.openAEVJsonMapper();

  /**
   * Gives an inject to a scenario, and to no simulation, and stamps it with the scenario's tenant:
   * the owner of an inject decides its tenant, whatever tenant the request or the job that creates
   * it runs in.
   */
  public static void attachToScenario(@NotNull Inject inject, @NotNull Scenario scenario) {
    inject.setScenario(scenario);
    inject.setExercise(null);
    inject.setTenant(scenario.getTenant());
  }

  /**
   * Gives an inject to a simulation, and to no scenario, and stamps it with the simulation's
   * tenant: the owner of an inject decides its tenant, whatever tenant the request or the job that
   * creates it runs in.
   */
  public static void attachToExercise(@NotNull Inject inject, @NotNull Exercise exercise) {
    inject.setExercise(exercise);
    inject.setScenario(null);
    inject.setTenant(exercise.getTenant());
  }

  /**
   * Creates a deep copy of an inject.
   *
   * <p>Duplicates all properties of the source inject including content, teams, assets, asset
   * groups, tags, and dependencies. The content is deep-copied to ensure modifications to the
   * duplicate don't affect the original.
   *
   * <p>The duplicated inject maintains references to the same exercise/scenario and injector
   * contract as the original.
   *
   * @param injectOrigin the inject to duplicate (must not be null)
   * @return a new inject instance with copied properties
   * @throws RuntimeException if the content cannot be serialized/deserialized
   */
  public static Inject duplicateInject(@NotNull Inject injectOrigin) {
    Inject duplicatedInject = new Inject();
    duplicatedInject.setTenant(injectOrigin.getTenant());
    duplicatedInject.setUser(injectOrigin.getUser());
    duplicatedInject.setTitle(injectOrigin.getTitle());
    duplicatedInject.setDescription(injectOrigin.getDescription());
    try {
      ObjectNode content =
          STATIC_MAPPER.readValue(
              STATIC_MAPPER.writeValueAsString(injectOrigin.getContent()), ObjectNode.class);
      duplicatedInject.setContent(content);
    } catch (JsonProcessingException e) {
      throw new RuntimeException(e);
    }
    duplicatedInject.setAllTeams(injectOrigin.isAllTeams());
    duplicatedInject.setTeams(injectOrigin.getTeams().stream().toList());
    duplicatedInject.setEnabled(injectOrigin.isEnabled());
    duplicatedInject.setDependsDuration(injectOrigin.getDependsDuration());
    duplicatedInject.setExecutionThresholdMinutes(injectOrigin.getExecutionThresholdMinutes());
    if (injectOrigin.getDependsOn() != null) {
      duplicatedInject.setDependsOn(injectOrigin.getDependsOn().stream().toList());
    }
    duplicatedInject.setCountry(injectOrigin.getCountry());
    duplicatedInject.setCity(injectOrigin.getCity());
    duplicatedInject.setInjectorContract(injectOrigin.getInjectorContract().orElse(null));
    duplicatedInject.setInjector(injectOrigin.getInjector());
    duplicatedInject.setAssetGroups(new ArrayList<>(injectOrigin.getAssetGroups()));
    duplicatedInject.setAssets(new ArrayList<>(injectOrigin.getAssets()));
    duplicatedInject.setCommunications(new ArrayList<>(injectOrigin.getCommunications()));
    duplicatedInject.setTags(new HashSet<>(injectOrigin.getTags()));

    duplicatedInject.setExercise(injectOrigin.getExercise());
    duplicatedInject.setScenario(injectOrigin.getScenario());
    duplicatedInject.setSecretReferences(new ArrayList<>(injectOrigin.getSecretReferences()));
    // Carry the recurrence schedule forward so a scheduled atomic testing keeps relaunching after
    // each occurrence (relaunch = duplicate + delete old).
    duplicatedInject.setRecurrence(injectOrigin.getRecurrence());
    duplicatedInject.setRecurrenceStart(injectOrigin.getRecurrenceStart());
    duplicatedInject.setRecurrenceEnd(injectOrigin.getRecurrenceEnd());
    duplicatedInject.setScheduledBy(injectOrigin.getScheduledBy());
    // launchedBy is deliberately NOT copied here: it must reflect whoever is relaunching THIS
    // occurrence, not the previous launcher. The caller (InjectService.doRelaunch) stamps it
    // explicitly right after duplication - never let it fall through as a silent copy the way
    // `user` and the recurrence fields above intentionally do.
    return duplicatedInject;
  }

  /**
   * Retrieve all inject expectations from a list of injects
   *
   * @param injects to retrive all inject expectations
   * @return a stream of all retrieve inject expectations
   */
  public static Stream<BaseInjectExpectation> extractInjectExpectationsFromInjects(
      List<Inject> injects) {
    return injects.stream().flatMap(inject -> inject.getExpectations().stream());
  }
}
