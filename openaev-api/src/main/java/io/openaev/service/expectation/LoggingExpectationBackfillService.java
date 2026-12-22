package io.openaev.service.expectation;

import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS;
import static io.openaev.utils.mapper.InjectExpectationMapper.NODE_EXPECTATION_TYPE;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Step;
import io.openaev.database.repository.InjectRepository;
import io.openaev.service.chaining.StepService;
import io.openaev.utils.injector_contract.InjectorContractContentUtils;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.StreamSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Gives a contract's Logging expectation to the injects and step templates that store theirs. */
@Service
@RequiredArgsConstructor
@Slf4j
public class LoggingExpectationBackfillService {

  private static final int INJECT_CHUNK_SIZE = 100;
  private static final String NODE_EXPECTATION_SCORE = "expectation_score";
  private static final String STEP_INJECT_CONTENT = "inject_content";
  public static final Set<EXPECTATION_TYPE> LOGGING_TRIGGERS =
      Set.of(EXPECTATION_TYPE.DETECTION, EXPECTATION_TYPE.PREVENTION);

  public record Backfilled(int injects, int steps) {}

  private final InjectRepository injectRepository;
  private final StepService stepService;
  private final InjectorContractContentUtils injectorContractContentUtils;
  private final ObjectMapper mapper;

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
      for (InjectRepository.InjectContent inject : injectRepository.findContentsByIds(chunk)) {
        Optional<ObjectNode> content = withLogging(inject.getContent(), logging);
        if (content.isPresent()) {
          // Content only: merging the inject would cascade to its associations and expectations.
          injectRepository.updateContent(inject.getId(), content.get(), Instant.now());
          updated++;
        }
      }
    }
    return updated;
  }

  private int addLoggingToSteps(String tenantId, String contractId, JsonNode logging) {
    List<Step> updated = new ArrayList<>();
    // Skips the logic map's editability check: a launched simulation's steps follow its injects.
    for (Step step :
        stepService.findTemplateStepsOutsideEndedSimulationsByContract(tenantId, contractId)) {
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
