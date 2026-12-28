package io.openaev.service.expectation;

import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS;
import static io.openaev.utils.mapper.InjectExpectationMapper.NODE_EXPECTATION_TYPE;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Step;
import io.openaev.database.repository.InjectRepository;
import io.openaev.service.chaining.StepService;
import io.openaev.utils.injector_contract.InjectorContractContentUtils;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.StreamSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Gives a contract's Logging expectation to the injects and step templates that store theirs. */
@Service
@RequiredArgsConstructor
@Slf4j
public class LoggingExpectationBackfillService {

  private static final int INJECT_CHUNK_SIZE = 100;
  private static final int WRITE_ATTEMPTS = 3;
  private static final String NODE_EXPECTATION_SCORE = "expectation_score";
  private static final String STEP_INJECT_CONTENT = "inject_content";
  public static final Set<EXPECTATION_TYPE> LOGGING_TRIGGERS =
      Set.of(EXPECTATION_TYPE.DETECTION, EXPECTATION_TYPE.PREVENTION);

  public record Backfilled(int injects, int steps) {}

  private final InjectRepository injectRepository;
  private final StepService stepService;
  private final InjectorContractContentUtils injectorContractContentUtils;
  private final ObjectMapper mapper;
  private final ApplicationEventPublisher eventPublisher;
  private final EntityManager entityManager;

  public boolean offersLogging(InjectorContract contract) {
    return loggingExpectation(contract).isPresent();
  }

  // Mandatory: the caller's transaction carries the tenant scope the reads need.
  @Transactional(rollbackFor = Exception.class, propagation = Propagation.MANDATORY)
  public Backfilled addLogging(String tenantId, InjectorContract contract) {
    Optional<JsonNode> logging = loggingExpectation(contract);
    if (logging.isEmpty()) {
      return new Backfilled(0, 0);
    }
    return new Backfilled(
        addLoggingToInjects(tenantId, contract.getId(), logging.get()),
        addLoggingToSteps(tenantId, contract.getId(), logging.get()));
  }

  private int addLoggingToInjects(String tenantId, String contractId, JsonNode logging) {
    List<String> injectIds =
        injectRepository.findInjectIdsByTenantIdAndInjectorContractIdsOutsideEndedSimulations(
            tenantId, List.of(contractId));
    int updated = 0;
    for (int start = 0; start < injectIds.size(); start += INJECT_CHUNK_SIZE) {
      List<String> chunk =
          injectIds.subList(start, Math.min(start + INJECT_CHUNK_SIZE, injectIds.size()));
      Map<String, ObjectNode> written = new LinkedHashMap<>();
      for (InjectRepository.InjectContent inject : injectRepository.findContentsByIds(chunk)) {
        writeLogging(inject, logging).ifPresent(content -> written.put(inject.getId(), content));
      }
      publishUpdates(tenantId, written);
      updated += written.size();
    }
    return updated;
  }

  private Optional<ObjectNode> writeLogging(InjectRepository.InjectContent read, JsonNode logging) {
    InjectRepository.InjectContent inject = read;
    for (int attempt = 0; attempt < WRITE_ATTEMPTS; attempt++) {
      Optional<ObjectNode> content = withLogging(inject.getContent(), logging);
      if (content.isEmpty()) {
        return Optional.empty();
      }
      // Content only: merging the inject would cascade to its associations and expectations.
      if (injectRepository.updateContentIfNotSavedSince(
              inject.getId(), content.get(), inject.getUpdatedAt(), Instant.now())
          == 1) {
        return content;
      }
      // Saved by someone else since it was read: start again from their content.
      List<InjectRepository.InjectContent> saved =
          injectRepository.findContentsByIds(List.of(inject.getId()));
      if (saved.isEmpty()) {
        return Optional.empty();
      }
      inject = saved.getFirst();
    }
    log.warn("Inject {} kept changing during the Logging backfill: left as it is.", read.getId());
    return Optional.empty();
  }

  // The content-only update skips ModelBaseListener: publish the event a save would have sent.
  private void publishUpdates(String tenantId, Map<String, ObjectNode> written) {
    if (written.isEmpty()) {
      return;
    }
    for (Inject inject : injectRepository.findAllByIdInTenant(written.keySet(), tenantId)) {
      if (!written.get(inject.getId()).equals(inject.getContent())) {
        // Loaded earlier in this transaction, before the update.
        entityManager.refresh(inject);
      }
      eventPublisher.publishEvent(new BaseEvent(ModelBaseListener.DATA_UPDATE, inject, mapper));
    }
  }

  private int addLoggingToSteps(String tenantId, String contractId, JsonNode logging) {
    List<Step> updated = new ArrayList<>();
    // Skips the logic map's editability check: a launched simulation's steps follow its injects.
    for (Step step :
        stepService.findTemplateStepsOutsideEndedSimulationsByContract(tenantId, contractId)) {
      // Reloads under a row lock: a step saved since the query keeps its edit, a later save waits.
      entityManager.refresh(step, LockModeType.PESSIMISTIC_WRITE);
      stepDataWithLogging(step, logging)
          .ifPresent(
              data -> {
                step.setData(data);
                updated.add(step);
              });
    }
    stepService.saveSteps(updated);
    return updated.size();
  }

  private Optional<String> stepDataWithLogging(Step step, JsonNode logging) {
    JsonNode data;
    try {
      data = mapper.readTree(step.getData());
    } catch (JsonProcessingException e) {
      log.warn("Unreadable data of chaining step {}: left without Logging.", step.getId());
      return Optional.empty();
    }
    if (!(data instanceof ObjectNode root)
        || !(root.get(STEP_INJECT_CONTENT) instanceof ObjectNode content)) {
      return Optional.empty();
    }
    return withLogging(content, logging)
        .map(
            updated -> {
              root.set(STEP_INJECT_CONTENT, updated);
              return root.toString();
            });
  }

  private Optional<JsonNode> loggingExpectation(InjectorContract contract) {
    return injectorContractContentUtils.getPredefinedExpectationNodes(contract).stream()
        .filter(node -> isType(node, EXPECTATION_TYPE.LOGGING))
        .findFirst();
  }

  private Optional<ObjectNode> withLogging(ObjectNode content, JsonNode logging) {
    JsonNode stored =
        content == null ? null : content.get(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS);
    if (stored == null || !stored.isArray()) {
      return Optional.empty();
    }
    List<JsonNode> expectations = StreamSupport.stream(stored.spliterator(), false).toList();
    boolean hasLogging = expectations.stream().anyMatch(e -> isType(e, EXPECTATION_TYPE.LOGGING));
    boolean hasTrigger =
        expectations.stream()
            .anyMatch(e -> LOGGING_TRIGGERS.stream().anyMatch(type -> isType(e, type)));
    if (hasLogging || !hasTrigger) {
      return Optional.empty();
    }
    ObjectNode added = logging.deepCopy();
    added.put(NODE_EXPECTATION_SCORE, 100);
    ObjectNode updated = content.deepCopy();
    ((ArrayNode) updated.get(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS)).add(added);
    return Optional.of(updated);
  }

  private static boolean isType(JsonNode expectation, EXPECTATION_TYPE type) {
    return type.name().equals(expectation.path(NODE_EXPECTATION_TYPE).asText());
  }
}
