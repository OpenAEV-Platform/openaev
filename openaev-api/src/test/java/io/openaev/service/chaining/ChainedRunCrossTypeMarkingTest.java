package io.openaev.service.chaining;

import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;
import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.openaev.database.model.ChainingMappedType;
import io.openaev.database.model.Condition;
import io.openaev.database.model.ConditionType;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.MappingType;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.MarkingPaths;
import io.openaev.database.model.PrimitiveType;
import io.openaev.database.model.Step;
import io.openaev.database.model.User;
import io.openaev.database.model.Workflow;
import io.openaev.database.repository.StepRepository;
import io.openaev.rest.exception.ChainingException;
import io.openaev.service.chaining.StepService.ReadySteps;
import io.openaev.service.marking_definition.MarkingDefinitionService;
import io.openaev.utils.fixtures.StepFixture;
import io.openaev.utils.fixtures.composers.StepComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/**
 * A port found first by a TLP:RED asset, then by a PAP:PURPLE one, consumed by a step on a third
 * asset A: the second producer is of another marking type than the first, so neither marking is
 * lower and both are kept as paths (ADR-027). The cases A1 to A4 of issue #10577, with TLP standing
 * for RON and PAP for LOS. The RED reader, who launches the run, also holds every other marking, as
 * the launcher must to write those branches.
 */
@WithMockUser
@Import(ChainedRunMarkingScenario.RequestOf.class)
@DisplayName("A chained run: a value found again under a marking of another type")
class ChainedRunCrossTypeMarkingTest extends ChainedRunMarkingScenario {

  @Autowired private MarkingDefinitionService markingDefinitionService;
  @Autowired private StepService stepService;
  @Autowired private StepRepository stepRepository;

  private String papPurple;
  private Endpoint purple;
  private User greenPurpleReader;
  private String redGroupId;
  private final List<User> otherReaders = new ArrayList<>();

  /** The consumer readied from the RED port, and the PURPLE port found again for it. */
  private record FoundAgain(
      Step consumer, String hashBefore, String hashAfter, MarkingPaths foundAgainMarking) {}

  @BeforeEach
  void seedAPurpleAssetAndAGreenPurpleReader() {
    String[] groupId = new String[1];
    inTenant(
        () -> {
          papPurple =
              markingDefinitionComposer
                  .forMarkingDefinition(
                      createMarkingDefinition(
                          MarkingDefinition.TYPE_PAP, uniqueDefinition(), 85, "#7b1fa2"))
                  .withTenantId(tenantId)
                  .persist()
                  .get()
                  .getId();
          purple = endpointWithAnAgent("purple");
          allow(workflow(), purple);
          TenantGroupComposer.Composer group = group("green-purple");
          greenPurpleReader = reader("green-purple", group);
          groupId[0] = group.get().getId();
          return null;
        });
    redGroupId =
        jdbc.queryForObject(
            "SELECT group_id FROM users_groups WHERE user_id = ?", String.class, redReader.getId());
    String grant = "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?)";
    jdbc.update(grant, groupId[0], tlpGreen);
    jdbc.update(grant, groupId[0], papPurple);
    jdbc.update(grant, redGroupId, papPurple);
    jdbc.update(
        "UPDATE assets SET marking_ids = ? WHERE asset_id = ?",
        new String[] {papPurple},
        purple.getId());
    clearanceCache.evictForUser(greenPurpleReader.getId());
    clearanceCache.evictForUser(redReader.getId());
  }

  @AfterEach
  void deleteTheReaders() {
    otherReaders.add(greenPurpleReader);
    for (User reader : otherReaders) {
      jdbc.update("DELETE FROM users WHERE user_id = ?", reader.getId());
      clearanceCache.evictForUser(reader.getId());
    }
  }

  @Test
  @DisplayName(
      "A1: on a TLP:GREEN target, the consumer keeps TLP:RED and takes PAP:PURPLE as a second"
          + " path: a TLP:GREEN & PAP:PURPLE reader sees it")
  void given_portFoundByRedThenPurpleOnAGreenTarget_should_addThePurplePathToTheConsumer() {
    // Arrange
    Endpoint target = targetMarked(tlpGreen);
    FoundAgain found = portFoundByRedThenPurple(target);
    String row = inTenant(() -> record(found.consumer(), target));
    assertThat(inRequestOf(greenPurpleReader, () -> detailOf(row))).isNull();

    // Act
    MarkingPaths merged = mergeIntoTheConsumer(found);

    // Assert
    assertThat(portMarking())
        .as("incomparable: the port keeps both producers, one path each")
        .containsExactlyInAnyOrder(path(tlpRed), path(papPurple));
    assertThat(found.hashAfter())
        .as("same combination: no second run")
        .isEqualTo(found.hashBefore());
    assertThat(merged.paths())
        .containsExactlyInAnyOrder(path(tlpRed, tlpGreen), path(papPurple, tlpGreen));
    assertThat(ChainingMarkings.fromJson(found.consumer().getData())).isEqualTo(merged);
    assertThat(inRequestOf(greenPurpleReader, () -> detailOf(row))).isNotNull();
    assertThat(inRequestOf(redReader, () -> detailOf(row))).isNotNull();
  }

  @Test
  @DisplayName(
      "A1 through the engine: the evaluation that finds the PURPLE port again runs nothing and"
          + " gives the executed consumer the PURPLE path")
  void given_portFoundAgainThroughTheEngine_should_mergeThePurplePathIntoTheExecutedConsumer() {
    // Arrange
    Endpoint target = targetMarked(tlpGreen);
    Step template =
        inTenant(
            () -> {
              Workflow run = workflow();
              syncPortUnder(ready(run, "red-discovery", red, List.of(noInput())), run);
              return templateConsumingAPort(run);
            });
    Step consumer = inTenant(() -> readyOn(readySteps(template).steps(), target));
    String row = inTenant(() -> record(consumer, target));
    assertThat(inRequestOf(greenPurpleReader, () -> detailOf(row))).isNull();
    inTenant(
        () -> {
          Workflow run = workflow();
          syncPortUnder(ready(run, "purple-discovery", purple, List.of(noInput())), run);
          return null;
        });

    // Act
    ReadySteps again = inTenant(() -> readySteps(template));

    // Assert
    assertThat(again.steps())
        .as("same combination: nothing runs again on the target")
        .noneMatch(step -> target.getId().equals(assetTargetOf(step)));
    assertThat(again.markingChanged()).isTrue();
    String data = inTenant(() -> stepRepository.findById(consumer.getId()).orElseThrow().getData());
    assertThat(ChainingMarkings.fromJson(data).paths())
        .containsExactlyInAnyOrder(path(tlpRed, tlpGreen), path(papPurple, tlpGreen));
    assertThat(inRequestOf(greenPurpleReader, () -> detailOf(row))).isNotNull();
    assertThat(inRequestOf(redReader, () -> detailOf(row))).isNotNull();
  }

  @Test
  @DisplayName(
      "A2: on a TLP:GREEN & PAP:PURPLE target, the PURPLE path makes the RED one redundant: a"
          + " TLP:GREEN & PAP:PURPLE reader sees the consumer")
  void given_portFoundByRedThenPurpleOnAGreenPurpleTarget_should_keepOnlyThePurplePath() {
    // Arrange
    Endpoint target = targetMarked(tlpGreen, papPurple);
    FoundAgain found = portFoundByRedThenPurple(target);
    String row = inTenant(() -> record(found.consumer(), target));
    assertThat(inRequestOf(greenPurpleReader, () -> detailOf(row))).isNull();

    // Act
    MarkingPaths merged = mergeIntoTheConsumer(found);

    // Assert
    assertThat(merged.paths())
        .as("whoever holds TLP:RED & TLP:GREEN & PAP:PURPLE also holds TLP:GREEN & PAP:PURPLE")
        .containsExactly(path(tlpGreen, papPurple));
    assertThat(inRequestOf(greenPurpleReader, () -> detailOf(row))).isNotNull();
    assertThat(inRequestOf(redReader, () -> detailOf(row))).isNotNull();
  }

  @Test
  @DisplayName(
      "A3: on a TRI:YELLOW target, the consumer holds PAP:PURPLE & TRI:YELLOW or TLP:RED &"
          + " TRI:YELLOW: a PAP:PURPLE & TRI:YELLOW reader sees it")
  void given_portFoundByRedThenPurpleOnAYellowTarget_should_letAPurpleYellowReaderSeeIt() {
    // Arrange
    String triYellow = markingOfType("TRI", 30);
    User purpleYellowReader = readerHolding("purple-yellow", papPurple, triYellow);
    Endpoint target = targetMarked(triYellow);
    FoundAgain found = portFoundByRedThenPurple(target);
    String row = inTenant(() -> record(found.consumer(), target));
    assertThat(inRequestOf(purpleYellowReader, () -> detailOf(row))).isNull();

    // Act
    MarkingPaths merged = mergeIntoTheConsumer(found);

    // Assert
    assertThat(merged.paths())
        .containsExactlyInAnyOrder(path(papPurple, triYellow), path(tlpRed, triYellow));
    assertThat(inRequestOf(purpleYellowReader, () -> detailOf(row))).isNotNull();
    assertThat(inRequestOf(redReader, () -> detailOf(row))).isNotNull();
  }

  @Test
  @DisplayName(
      "A4: the values the consumer produced take its PURPLE path too, so the next step on a"
          + " PEN:BLUE target is seen by a PAP:PURPLE & TRI:YELLOW & PEN:BLUE reader")
  void given_chainExtendedToABlueTarget_should_carryThePurplePathToTheNextStep() {
    // Arrange: A runs on the YELLOW target and produces port 8080, consumed by D on the BLUE one
    String triYellow = markingOfType("TRI", 30);
    String penBlue = markingOfType("PEN", 30);
    User reader = readerHolding("purple-yellow-blue", papPurple, triYellow, penBlue);
    Endpoint a = targetMarked(triYellow);
    Endpoint d = targetMarked(penBlue);
    FoundAgain found = portFoundByRedThenPurple(a);
    Step template = template("next");
    Step next =
        inTenant(
            () -> {
              syncPortUnder(found.consumer(), workflow(), SECOND_PORT);
              return ready(
                  workflow(),
                  template,
                  d,
                  consuming(consumingAPort(template, workflow()), SECOND_PORT));
            });
    String rowA = inTenant(() -> record(found.consumer(), a));
    String rowD = inTenant(() -> record(next, d));
    assertThat(inRequestOf(reader, () -> detailOf(rowD))).isNull();

    // Act: A takes the PURPLE path, then the engine merges it into what A produced, and D's
    // combination, found again, merges it into D
    MarkingPaths mergedA = mergeIntoTheConsumer(found);
    inTenant(
        () -> {
          workflowStateService.mergeMarkingOfState(
              portOutput(SECOND_PORT),
              Map.of("Port", ChainingMappedType.primitive(PrimitiveType.Port)),
              workflow(),
              mergedA);
          return null;
        });
    MarkingPaths foundAgainD =
        inTenant(
            () ->
                ChainingMarkings.fromJson(
                    injectExecutionStep
                        .expandTargetBatches(
                            consuming(consumingAPort(template, workflow()), SECOND_PORT),
                            workflow(),
                            template)
                        .stream()
                        .filter(batch -> d.getId().equals(assetTargetOf(batch)))
                        .findFirst()
                        .orElseThrow()
                        .inputString()));
    MarkingPaths mergedD = mergeInto(next, foundAgainD);

    // Assert
    assertThat(mergedD.paths())
        .containsExactlyInAnyOrder(
            path(papPurple, triYellow, penBlue), path(tlpRed, triYellow, penBlue));
    assertThat(inRequestOf(reader, () -> detailOf(rowA))).isNotNull();
    assertThat(inRequestOf(reader, () -> detailOf(rowD))).isNotNull();
  }

  /** A definition of {@code type}, held by the RED reader who launches the run. */
  private String markingOfType(String type, int order) {
    String id =
        inTenant(
            () ->
                markingDefinitionComposer
                    .forMarkingDefinition(
                        createMarkingDefinition(type, uniqueDefinition(), order, "#fbc02d"))
                    .withTenantId(tenantId)
                    .persist()
                    .get()
                    .getId());
    jdbc.update("INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?)", redGroupId, id);
    clearanceCache.evictForUser(redReader.getId());
    return id;
  }

  private User readerHolding(String name, String... markingIds) {
    TenantGroupComposer.Composer[] group = new TenantGroupComposer.Composer[1];
    User reader =
        inTenant(
            () -> {
              group[0] = group(name);
              return reader(name, group[0]);
            });
    for (String markingId : markingIds) {
      jdbc.update(
          "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?)",
          group[0].get().getId(),
          markingId);
    }
    clearanceCache.evictForUser(reader.getId());
    otherReaders.add(reader);
    return reader;
  }

  private static JsonObject portOutput(String port) {
    JsonObject output = new JsonObject();
    JsonArray ports = new JsonArray();
    ports.add(port);
    output.add("Port", ports);
    return output;
  }

  private Endpoint targetMarked(String... markingIds) {
    Endpoint target =
        inTenant(
            () -> {
              Endpoint endpoint = endpointWithAnAgent("target");
              allow(workflow(), endpoint);
              return endpoint;
            });
    jdbc.update("UPDATE assets SET marking_ids = ? WHERE asset_id = ?", markingIds, target.getId());
    return target;
  }

  /**
   * What the engine does: the RED asset finds the port, the consumer runs on {@code target}, then
   * the PURPLE asset finds the same port and the consumer's combination comes back, expanded on the
   * same target.
   */
  private FoundAgain portFoundByRedThenPurple(Endpoint target) {
    return inTenant(
        () -> {
          Workflow run = workflow();
          Step redDiscovery = ready(run, "red-discovery", red, List.of(noInput()));
          syncPortUnder(redDiscovery, run);

          Step template = template("consumer");
          List<ConditionService.ExecutionBatch> before = consumingAPort(template, run);
          Step consumer = ready(run, template, target, before);

          Step purpleDiscovery = ready(run, "purple-discovery", purple, List.of(noInput()));
          syncPortUnder(purpleDiscovery, run);

          List<ConditionService.ExecutionBatch> after = consumingAPort(template, run);
          String afterInput =
              injectExecutionStep.expandTargetBatches(after, run, template).stream()
                  .filter(batch -> target.getId().equals(assetTargetOf(batch)))
                  .findFirst()
                  .orElseThrow()
                  .inputString();
          return new FoundAgain(
              consumer,
              before.getFirst().hash(),
              after.getFirst().hash(),
              ChainingMarkings.fromJson(afterInput));
        });
  }

  /** A persisted step template that consumes a port from the global state through a mapper. */
  private Step templateConsumingAPort(Workflow run) {
    Step template = StepFixture.getDefaultStepTemplate();
    template.setWorkflow(run);
    StepComposer.Composer composed = stepComposer.forStep(template).persist();
    Condition portMapper = new Condition();
    portMapper.setType(ConditionType.MAPPER);
    portMapper.setMappingType(MappingType.GLOBAL);
    portMapper.setKeyTypes(List.of(PrimitiveType.Port));
    portMapper.setWorkflowId(run.getId());
    conditionComposer.forCondition(portMapper).withStep(composed).persist();
    return composed.get();
  }

  private ReadySteps readySteps(Step template) {
    try {
      return stepService.readySteps(template, workflow(), "{}");
    } catch (ChainingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Step readyOn(List<Step> steps, Endpoint target) {
    return steps.stream()
        .filter(step -> target.getId().equals(assetTargetOf(step)))
        .findFirst()
        .orElseThrow();
  }

  /** The asset a READY step targets, as it is baked into its data; null for a raw IP. */
  private static String assetTargetOf(Step step) {
    JsonObject target =
        JsonParser.parseString(step.getData())
            .getAsJsonObject()
            .getAsJsonObject("_chaining_target");
    return target != null && "ASSET".equals(target.get("type").getAsString())
        ? target.get("assetId").getAsString()
        : null;
  }

  private List<List<String>> portMarking() {
    return inTenant(
        () ->
            workflowStateService
                .loadGlobalEntries(workflow(), List.of("Port"), false)
                .markingOf("Port", PORT)
                .paths());
  }

  /**
   * What the engine does with the combination found again: merges its marking into the one of the
   * executed consumer (ADR-027) and hands the result to the step, its outputs and its rows.
   */
  private MarkingPaths mergeIntoTheConsumer(FoundAgain found) {
    return mergeInto(found.consumer(), found.foundAgainMarking());
  }

  private MarkingPaths mergeInto(Step step, MarkingPaths foundAgain) {
    MarkingPaths stored = ChainingMarkings.fromJson(step.getData());
    Set<String> ids = new HashSet<>(stored.ids());
    ids.addAll(foundAgain.ids());
    Map<String, MarkingDefinition> definitions =
        inTenant(() -> markingDefinitionService.findAllByIds(ids, tenantId)).stream()
            .collect(Collectors.toMap(MarkingDefinition::getId, definition -> definition));
    MarkingPaths merged = ChainingMarkings.merge(definitions, stored, foundAgain);
    inTenant(
        () -> {
          injectExecutionStep.replaceMarking(step, merged);
          return null;
        });
    return merged;
  }
}
