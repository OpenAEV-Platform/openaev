package io.openaev.service.chaining;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.openaev.api.chaining.dto.ConditionCreateInput;
import io.openaev.api.chaining.dto.EventInput;
import io.openaev.api.chaining.dto.EventOutput;
import io.openaev.database.model.*;
import io.openaev.database.repository.ConditionRepository;
import io.openaev.database.repository.StepRepository;
import io.openaev.database.repository.WorkflowRepository;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ChainingException;
import io.openaev.rest.exception.WorkflowNotEditableException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.marking_definition.MarkingDefinitionService;
import io.openaev.utils.ConditionUtils;
import jakarta.persistence.EntityNotFoundException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class ConditionServiceTest {

  @Spy @InjectMocks private ConditionService conditionService;
  @Captor private ArgumentCaptor<Condition> conditionCaptor;
  @Captor private ArgumentCaptor<List<Condition>> conditionsCaptor;
  @Mock private ConditionRepository conditionRepository;
  @Mock private StepRepository stepRepository;
  @Mock private WorkflowRepository workflowRepository;
  @Mock private WorkflowStateService workflowStateService;
  @Mock private MarkingDefinitionService markingDefinitionService;
  @Mock private PreviewFeatureService previewFeatureService;
  @Spy private ConditionUtils conditionUtils;

  /**
   * A condition tree is always created under a workflow that exists, and the service now takes the
   * row's tenant from it. Lenient so the tests that never reach a workflow lookup, and the ones
   * that stub a specific id of their own, are unaffected.
   */
  @BeforeEach
  void anyWorkflowResolvesToATenant() {
    Workflow workflow = new Workflow();
    workflow.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    lenient().when(workflowRepository.findById(anyString())).thenReturn(Optional.of(workflow));
    // The suite runs with the MARKING feature on.
    lenient().when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)).thenReturn(true);
  }

  /* ============================================================
   * isMapperCondition
   * ============================================================ */
  @Nested
  class IsMapperCondition {

    static Stream<ConditionType> allConditionTypes() {
      return Stream.of(ConditionType.values());
    }

    @ParameterizedTest(name = "{index} => type={0}")
    @MethodSource("allConditionTypes")
    void shouldReturnExpected_forGivenConditionType(ConditionType type) {
      // -------- Prepare --------
      Condition condition = mock(Condition.class);
      when(condition.getType()).thenReturn(type);

      assertEquals(type, condition.getType());

      boolean expected = type == ConditionType.MAPPER;

      // -------- Act --------
      boolean actual = conditionUtils.isMapperCondition(condition);

      // -------- Assert --------
      assertEquals(expected, actual);
    }
  }

  /* ============================================================
   * isFilterCondition
   * ============================================================ */
  @Nested
  class IsFilterCondition {

    static Stream<ConditionType> allConditionTypes() {
      return Stream.of(ConditionType.values());
    }

    @ParameterizedTest(name = "{index} => type={0}")
    @MethodSource("allConditionTypes")
    void shouldReturnExpected_forGivenConditionType(ConditionType type) {
      // -------- Prepare --------
      Condition condition = mock(Condition.class);
      when(condition.getType()).thenReturn(type);

      assertEquals(type, condition.getType());

      boolean expected = !(type == ConditionType.MAPPER || type == ConditionType.DEPEND_ON);
      // -------- Act --------
      boolean result = conditionUtils.isFilterCondition(condition);

      // -------- Assert --------
      assertEquals(expected, result);
    }
  }

  /* ============================================================
   * saveCondition / saveAllConditions / findAllConditionsByStepId
   * ============================================================ */
  @Nested
  class RepositoryDelegation {

    @Test
    void shouldSaveCondition_andReturnSavedInstance() {
      // -------- Prepare --------
      Condition condition = mock(Condition.class);
      Condition saved = mock(Condition.class);

      when(conditionRepository.save(condition)).thenReturn(saved);

      // -------- Act --------
      Condition result = conditionService.saveCondition(condition);

      // -------- Assert --------
      assertSame(saved, result);

      verify(conditionRepository).save(conditionCaptor.capture());
      assertSame(condition, conditionCaptor.getValue());

      verifyNoMoreInteractions(conditionRepository);
    }

    @Test
    void shouldSaveAllConditions_andReturnSavedList() {
      // -------- Prepare --------
      List<Condition> conditions = List.of(mock(Condition.class), mock(Condition.class));
      List<Condition> saved = List.of(mock(Condition.class));

      when(conditionRepository.saveAll(conditions)).thenReturn(saved);

      // -------- Act --------
      List<Condition> result = conditionService.saveAllConditions(conditions);

      // -------- Assert --------
      assertSame(saved, result);

      verify(conditionRepository).saveAll(conditionsCaptor.capture());
      assertSame(conditions, conditionsCaptor.getValue());

      verifyNoMoreInteractions(conditionRepository);
    }

    @Test
    void shouldFindAllConditionsByStepId() {
      // -------- Prepare --------
      String stepId = UUID.randomUUID().toString();
      List<Condition> expected = List.of(mock(Condition.class), mock(Condition.class));

      when(conditionRepository.findAllLinkedToStepId(stepId)).thenReturn(expected);

      // -------- Act --------
      List<Condition> result = conditionService.findAllConditionsByStepId(stepId);

      // -------- Assert --------
      assertSame(expected, result);

      verify(conditionRepository).findAllLinkedToStepId(stepId);
      verifyNoMoreInteractions(conditionRepository);
    }
  }

  /* ============================================================
   * checkCondition
   * ============================================================ */
  @Nested
  class CheckCondition {

    @ParameterizedTest(name = "{index} => templates={0}")
    @MethodSource("noConditionTemplates")
    void shouldReturnSingleBatchWithInput_whenNoConditionTemplates(List<Condition> templates)
        throws ChainingException {
      // -------- Prepare --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();
      when(stepTemplate.getId()).thenReturn(stepId);

      when(conditionRepository.findAllLinkedToStepId(stepId)).thenReturn(templates);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertEquals(1, result.size());
      assertEquals("{\"in\":1}", result.getFirst().inputString());
      assertTrue(result.getFirst().usedMappers().isEmpty());

      verify(conditionRepository).findAllLinkedToStepId(stepId);
    }

    static Stream<Arguments> noConditionTemplates() {
      return Stream.of(Arguments.of((List<Condition>) null), Arguments.of(Collections.emptyList()));
    }

    @Test
    void shouldDelegateToExtractInputsForStepExecution_withMapperConditionsOnly()
        throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();
      when(stepTemplate.getId()).thenReturn(stepId);
      Condition filterTemplate = mock(Condition.class);
      Condition mapperTemplate = mock(Condition.class);
      List<Condition> conditions = List.of(filterTemplate, mapperTemplate);

      doReturn(conditions).when(conditionService).findAllConditionsByStepId(stepId);
      when(filterTemplate.getType()).thenReturn(ConditionType.MAPPER);
      when(conditionUtils.isMapperCondition(filterTemplate)).thenReturn(false);
      when(conditionUtils.isMapperCondition(mapperTemplate)).thenReturn(true);

      List<ConditionService.ExecutionBatch> expected =
          List.of(
              new ConditionService.ExecutionBatch("{\"IPv4\":\"10.10.10.10\"}", List.of(), null));
      doReturn(expected)
          .when(conditionService)
          .prepareInputsForStepExecution(stepTemplate, workflowRun, List.of(mapperTemplate));

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertEquals(expected, result);
      verify(conditionService)
          .prepareInputsForStepExecution(stepTemplate, workflowRun, List.of(mapperTemplate));
    }
  }

  /* ============================================================
   * prepareInputsForStepExecution — correlated + fallback batching
   * ============================================================ */
  @Nested
  class PrepareInputsForStepExecution {
    private final Gson gson = new Gson();

    private Condition mapper(MappingType mappingType, PrimitiveType keyType, String value) {
      Condition mapper = new Condition();
      mapper.setType(ConditionType.MAPPER);
      mapper.setMappingType(mappingType);
      mapper.setKeyTypes(List.of(keyType));
      mapper.setValue(value);
      return mapper;
    }

    private Condition mapper(MappingType mappingType, List<PrimitiveType> keyTypes, String value) {
      Condition mapper = new Condition();
      mapper.setType(ConditionType.MAPPER);
      mapper.setMappingType(mappingType);
      mapper.setKeyTypes(keyTypes);
      mapper.setValue(value);
      return mapper;
    }

    private WorkflowStateEntries.Input input(String key, String... values) {
      return WorkflowStateEntries.Input.builder()
          .key(key)
          .values(new HashSet<>(Set.of(values)))
          .build();
    }

    private WorkflowStateEntries.Correlated correlated(
        String type, WorkflowStateEntries.Pair... values) {
      return WorkflowStateEntries.Correlated.builder()
          .type(type)
          .values(new HashSet<>(Set.of(values)))
          .build();
    }

    private WorkflowStateEntries entries(
        List<WorkflowStateEntries.Input> inputs, List<WorkflowStateEntries.Correlated> correlated) {
      return new WorkflowStateEntries(
          new ArrayList<>(inputs), new ArrayList<>(correlated), new HashSet<>());
    }

    private WorkflowStateEntries entries(
        List<WorkflowStateEntries.Input> inputs,
        List<WorkflowStateEntries.Correlated> correlated,
        Set<String> hashExecution) {
      return new WorkflowStateEntries(
          new ArrayList<>(inputs), new ArrayList<>(correlated), new HashSet<>(hashExecution));
    }

    private String hashCombo(Map<String, String> combo) {
      return ChainingHashUtils.hashCombo(combo);
    }

    private JsonObject inputJson(ConditionService.ExecutionBatch batch) {
      return JsonParser.parseString(batch.inputString()).getAsJsonObject();
    }

    @Test
    void given_noCorrelatedData_should_buildFallbackCartesianBatches() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      List<Condition> mappers =
          List.of(
              mapper(MappingType.GLOBAL, PrimitiveType.IPv4, null),
              mapper(MappingType.GLOBAL, PrimitiveType.Port, null));

      WorkflowStateEntries globalEntries =
          entries(
              List.of(input("IPv4", "10.0.0.1", "10.0.0.2"), input("Port", "80", "443")),
              List.of());
      WorkflowStateEntries localEntries = entries(List.of(), List.of());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(4, batches.size());
      Set<String> pairs =
          batches.stream()
              .map(
                  b -> {
                    JsonObject json = inputJson(b);
                    return json.get("IPv4").getAsString() + ":" + json.get("Port").getAsString();
                  })
              .collect(java.util.stream.Collectors.toSet());
      assertEquals(Set.of("10.0.0.1:80", "10.0.0.1:443", "10.0.0.2:80", "10.0.0.2:443"), pairs);
    }

    @Test
    void given_markedGlobalEntry_should_carryItsMarkingInTheBatchInput() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);
      List<Condition> mappers =
          List.of(
              mapper(MappingType.GLOBAL, PrimitiveType.IPv4, null),
              mapper(MappingType.GLOBAL, PrimitiveType.Port, null));
      WorkflowStateEntries globalEntries =
          entries(List.of(input("IPv4", "10.0.0.1"), input("Port", "80")), List.of());
      globalEntries.putMarking("IPv4", "10.0.0.1", MarkingPaths.single(List.of("red")));
      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(entries(List.of(), List.of()));

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size());
      assertEquals(
          List.of(List.of("red")), ChainingMarkings.fromJson(batches.get(0).inputString()).paths());
      assertEquals("80", inputJson(batches.get(0)).get("Port").getAsString());
    }

    @Test
    void given_markedLocalAndGlobalEntries_should_unionTheirMarkings() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);
      List<Condition> mappers =
          List.of(
              mapper(MappingType.GLOBAL, PrimitiveType.IPv4, null),
              mapper(MappingType.LOCAL, PrimitiveType.Port, null));
      WorkflowStateEntries globalEntries = entries(List.of(input("IPv4", "10.0.0.1")), List.of());
      globalEntries.putMarking("IPv4", "10.0.0.1", MarkingPaths.single(List.of("red")));
      WorkflowStateEntries localEntries = entries(List.of(input("Port", "80")), List.of());
      localEntries.putMarking("Port", "80", MarkingPaths.single(List.of("amber")));
      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size());
      assertEquals(
          List.of(List.of("amber", "red")),
          ChainingMarkings.fromJson(batches.get(0).inputString()).paths());
    }

    @Test
    void given_oneMarkedValueOfTwo_should_markOnlyTheBatchThatConsumesIt() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);
      List<Condition> mappers = List.of(mapper(MappingType.GLOBAL, PrimitiveType.IPv4, null));
      WorkflowStateEntries globalEntries =
          entries(List.of(input("IPv4", "10.0.0.1", "10.0.0.2")), List.of());
      globalEntries.putMarking("IPv4", "10.0.0.1", MarkingPaths.single(List.of("red")));
      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(entries(List.of(), List.of()));

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(2, batches.size());
      for (ConditionService.ExecutionBatch batch : batches) {
        boolean marked = inputJson(batch).get("IPv4").getAsString().equals("10.0.0.1");
        assertEquals(
            marked ? List.of(List.of("red")) : List.of(),
            ChainingMarkings.fromJson(batch.inputString()).paths());
        // The marking stays out of the anti-replay hash: an executed combination never runs again.
        Map<String, String> combo = Map.of("mapper#0", inputJson(batch).get("IPv4").getAsString());
        assertEquals(hashCombo(combo), batch.hash());
      }
    }

    @Test
    void given_valueMarkedInTheOtherPool_should_takeTheMarkingOfThePoolTheMapperReads() {
      // -------- Arrange --------
      // A LOCAL IP and a GLOBAL port: the local pool also holds port 445, RED, which no mapper
      // reads; the global 445 the port mapper takes is GREEN.
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);
      List<Condition> mappers =
          List.of(
              mapper(MappingType.LOCAL, PrimitiveType.IPv4, null),
              mapper(MappingType.GLOBAL, PrimitiveType.Port, null));
      WorkflowStateEntries localEntries =
          entries(List.of(input("IPv4", "10.0.0.1"), input("Port", "445")), List.of());
      localEntries.putMarking("IPv4", "10.0.0.1", MarkingPaths.single(List.of("green")));
      localEntries.putMarking("Port", "445", MarkingPaths.single(List.of("red")));
      WorkflowStateEntries globalEntries = entries(List.of(input("Port", "445")), List.of());
      globalEntries.putMarking("Port", "445", MarkingPaths.single(List.of("green")));
      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size());
      assertEquals(
          List.of(List.of("green")),
          ChainingMarkings.fromJson(batches.get(0).inputString()).paths());
    }

    @Test
    void given_valueLoweredButStillInARedTuple_should_markOnlyTheBatchesTakingTheTuple()
        throws ChainingException {
      // -------- Arrange --------
      // Port 445 was found in a RED tuple, then again by a GREEN producer: its input entry is
      // GREEN, the tuple stays RED. The host was found by the RED producer only.
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);
      List<Condition> portOnly = List.of(mapper(MappingType.GLOBAL, PrimitiveType.Port, null));
      WorkflowStateEntries.Correlated redTuple =
          correlated(
              "PortsScan",
              new WorkflowStateEntries.Pair("Host", "10.0.0.9"),
              new WorkflowStateEntries.Pair("Port", "445"));
      redTuple.setMarking(MarkingPaths.single(List.of("red")));
      WorkflowStateEntries globalEntries =
          entries(List.of(input("Port", "445"), input("Host", "10.0.0.9")), List.of(redTuple));
      globalEntries.putMarking("Port", "445", MarkingPaths.single(List.of("green")));
      globalEntries.putMarking("Host", "10.0.0.9", MarkingPaths.single(List.of("red")));
      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      lenient()
          .when(
              workflowStateService.loadLocalEntries(
                  eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(entries(List.of(), List.of()));

      // -------- Act --------
      List<ConditionService.ExecutionBatch> portBatches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, portOnly);
      String stepId = UUID.randomUUID().toString();
      when(stepTemplate.getId()).thenReturn(stepId);
      when(workflowRun.getTenant()).thenReturn(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      doReturn(
              List.of(
                  mapper(MappingType.GLOBAL, PrimitiveType.Host, null),
                  mapper(MappingType.GLOBAL, PrimitiveType.Port, null)))
          .when(conditionService)
          .findAllConditionsByStepId(stepId);
      List<ConditionService.ExecutionBatch> tupleBatches =
          conditionService.checkCondition(stepTemplate, workflowRun, "{}");

      // -------- Assert --------
      assertEquals(1, portBatches.size());
      assertEquals(
          List.of(List.of("green")),
          ChainingMarkings.fromJson(portBatches.get(0).inputString()).paths(),
          "a port-only consumer reads the lowered input entry");
      assertEquals(1, tupleBatches.size());
      assertEquals(
          List.of(List.of("red")),
          ChainingMarkings.fromJson(tupleBatches.get(0).inputString()).paths(),
          "a consumer of the host keeps the marking of its only producer, once");
    }

    @Test
    void given_executedCombinationWhileMarkingsAreTracked_should_keepItForTheMarkingComparison() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);
      List<Condition> mappers = List.of(mapper(MappingType.LOCAL, PrimitiveType.IPv4, null));
      String executedHash = hashCombo(Map.of("mapper#0", "10.0.0.1"));
      WorkflowStateEntries localEntries =
          entries(List.of(input("IPv4", "10.0.0.1")), List.of(), Set.of(executedHash));
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size(), "StepService drops it after comparing the markings");
      assertEquals(executedHash, batches.get(0).hash());
    }

    @Test
    void given_markedEntriesWithMarkingsOff_should_carryNoMarking() {
      // -------- Arrange --------
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)).thenReturn(false);
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);
      List<Condition> mappers = List.of(mapper(MappingType.GLOBAL, PrimitiveType.IPv4, null));
      WorkflowStateEntries globalEntries = entries(List.of(input("IPv4", "10.0.0.1")), List.of());
      globalEntries.putMarking("IPv4", "10.0.0.1", MarkingPaths.single(List.of("red")));
      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(entries(List.of(), List.of()));

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size());
      assertFalse(inputJson(batches.get(0)).has(ChainingMarkings.KEY));
    }

    @Test
    void given_unmarkedEntries_should_leaveTheBatchInputWithoutMarkingKey() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);
      List<Condition> mappers = List.of(mapper(MappingType.GLOBAL, PrimitiveType.IPv4, null));
      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(entries(List.of(input("IPv4", "10.0.0.1")), List.of()));
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(entries(List.of(), List.of()));

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size());
      assertFalse(inputJson(batches.get(0)).has(ChainingMarkings.KEY));
    }

    @Test
    void given_mapperWithMultipleKeyTypes_should_generateOneBatchPerMatchedPrimitiveValue() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      List<Condition> mappers =
          List.of(
              mapper(MappingType.GLOBAL, List.of(PrimitiveType.IPv4, PrimitiveType.Service), null));

      WorkflowStateEntries globalEntries =
          entries(List.of(input("IPv4", "10.0.0.1"), input("Service", "ssh")), List.of());
      WorkflowStateEntries localEntries = entries(List.of(), List.of());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(2, batches.size());
      Set<String> payloads =
          batches.stream()
              .map(
                  b -> {
                    JsonObject json = inputJson(b);
                    if (json.has("IPv4")) {
                      return "IPv4:" + json.get("IPv4").getAsString();
                    }
                    return "Service:" + json.get("Service").getAsString();
                  })
              .collect(java.util.stream.Collectors.toSet());
      assertEquals(Set.of("IPv4:10.0.0.1", "Service:ssh"), payloads);
    }

    @Test
    void given_localAndGlobalSubsetCorrelation_should_completeUncoveredKeyFromMappedPool() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      List<Condition> mappers =
          List.of(
              mapper(MappingType.LOCAL, PrimitiveType.IPv4, null),
              mapper(MappingType.GLOBAL, PrimitiveType.Port, null),
              mapper(MappingType.DEFAULT, PrimitiveType.Text, "static-default"));

      WorkflowStateEntries localEntries =
          entries(
              List.of(input("IPv4", "10.0.0.1")),
              List.of(correlated("LocalIp", new WorkflowStateEntries.Pair("IPv4", "10.0.0.1"))));
      WorkflowStateEntries globalEntries = entries(List.of(input("Port", "80", "443")), List.of());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(2, batches.size());
      for (ConditionService.ExecutionBatch batch : batches) {
        JsonObject json = inputJson(batch);
        assertEquals("10.0.0.1", json.get("IPv4").getAsString());
        assertTrue(Set.of("80", "443").contains(json.get("Port").getAsString()));
        assertEquals("static-default", json.get("Text").getAsString());
      }
    }

    @Test
    void given_localCorrelatedCoversRequiredKeys_shouldAlsoGenerateBestEffortCombinations() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      List<Condition> mappers =
          List.of(
              mapper(MappingType.LOCAL, PrimitiveType.Port, null),
              mapper(MappingType.GLOBAL, PrimitiveType.Host, null));

      WorkflowStateEntries localEntries =
          entries(
              List.of(input("Port", "5040")),
              List.of(
                  correlated(
                      "PortsScan",
                      new WorkflowStateEntries.Pair("Host", "0.0.0.0"),
                      new WorkflowStateEntries.Pair("Port", "5040"),
                      new WorkflowStateEntries.Pair("Service", "TCP"))));
      WorkflowStateEntries globalEntries =
          entries(List.of(input("Host", "0.0.0.0", "1.1.1.1", "2.2.2.2", "3.3.3.3")), List.of());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(4, batches.size());
      Set<String> hostPorts =
          batches.stream()
              .map(
                  b -> {
                    JsonObject json = inputJson(b);
                    return json.get("Host").getAsString() + ":" + json.get("Port").getAsString();
                  })
              .collect(java.util.stream.Collectors.toSet());
      assertEquals(
          Set.of("0.0.0.0:5040", "1.1.1.1:5040", "2.2.2.2:5040", "3.3.3.3:5040"), hostPorts);
    }

    @Test
    void given_localMappersAndCorrelatedOnly_should_generateBatchEvenIfHostNotInInputs() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      List<Condition> mappers =
          List.of(
              mapper(MappingType.LOCAL, PrimitiveType.Port, null),
              mapper(MappingType.LOCAL, PrimitiveType.Host, null));

      WorkflowStateEntries localEntries =
          entries(
              List.of(input("Port", "5040")),
              List.of(
                  correlated(
                      "PortsScan",
                      new WorkflowStateEntries.Pair("Host", "0.0.0.0"),
                      new WorkflowStateEntries.Pair("Port", "5040"),
                      new WorkflowStateEntries.Pair("Service", "TCP"))));

      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size());
      JsonObject json = inputJson(batches.getFirst());
      assertEquals("5040", json.get("Port").getAsString());
      assertEquals("0.0.0.0", json.get("Host").getAsString());
    }

    @Test
    void
        given_portInLocalCorrelatedAndHostInGlobalState_should_completeHostFromGlobalMappingType() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      List<Condition> mappers =
          List.of(
              mapper(MappingType.LOCAL, PrimitiveType.Port, null),
              mapper(MappingType.GLOBAL, PrimitiveType.Host, null));

      WorkflowStateEntries localEntries =
          entries(
              List.of(),
              List.of(
                  correlated(
                      "PortsScan",
                      new WorkflowStateEntries.Pair("Port", "5040"),
                      new WorkflowStateEntries.Pair("Filename", "scan.txt"))));
      WorkflowStateEntries globalEntries =
          entries(List.of(input("Host", "1.1.1.1", "2.2.2.2")), List.of());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(2, batches.size());
      Set<String> hostPorts =
          batches.stream()
              .map(
                  b -> {
                    JsonObject json = inputJson(b);
                    return json.get("Host").getAsString() + ":" + json.get("Port").getAsString();
                  })
              .collect(java.util.stream.Collectors.toSet());
      assertEquals(Set.of("1.1.1.1:5040", "2.2.2.2:5040"), hostPorts);
    }

    @Test
    void given_fullCorrelatedCoverageButAlreadyExecuted_shouldKeepBestEffortCombinations() {
      // -------- Arrange --------
      // Markings off: the executed combination is dropped here (on, StepService drops it)
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)).thenReturn(false);
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      List<Condition> mappers =
          List.of(
              mapper(MappingType.LOCAL, PrimitiveType.Port, null),
              mapper(MappingType.GLOBAL, PrimitiveType.Host, null));

      // Hash identity is keyed by mapper position ("mapper#<index in mappers list>"), not by
      // source type name, so it stays unique even when mappers share a source type.
      Map<String, String> executedCombo = new java.util.TreeMap<>();
      executedCombo.put("mapper#0", "5040"); // Port mapper (index 0)
      executedCombo.put("mapper#1", "0.0.0.0"); // Host mapper (index 1)
      String executedHash = hashCombo(executedCombo);

      WorkflowStateEntries localEntries =
          entries(
              List.of(input("Port", "5040")),
              List.of(
                  correlated(
                      "PortsScan",
                      new WorkflowStateEntries.Pair("Host", "0.0.0.0"),
                      new WorkflowStateEntries.Pair("Port", "5040"),
                      new WorkflowStateEntries.Pair("Service", "TCP"))),
              Set.of(executedHash));
      WorkflowStateEntries globalEntries =
          entries(List.of(input("Host", "0.0.0.0", "1.1.1.1", "2.2.2.2", "3.3.3.3")), List.of());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(3, batches.size());
      Set<String> hostPorts =
          batches.stream()
              .map(
                  b -> {
                    JsonObject json = inputJson(b);
                    return json.get("Host").getAsString() + ":" + json.get("Port").getAsString();
                  })
              .collect(java.util.stream.Collectors.toSet());
      assertEquals(Set.of("1.1.1.1:5040", "2.2.2.2:5040", "3.3.3.3:5040"), hostPorts);
    }

    @Test
    void given_supersetCorrelatedTuple_should_ignoreExtraKeysOutsideMapperScope() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      List<Condition> mappers =
          List.of(
              mapper(MappingType.GLOBAL, PrimitiveType.IPv4, null),
              mapper(MappingType.GLOBAL, PrimitiveType.Port, null));

      WorkflowStateEntries globalEntries =
          entries(
              List.of(input("IPv4", "10.0.0.1"), input("Port", "443")),
              List.of(
                  correlated(
                      "RichTuple",
                      new WorkflowStateEntries.Pair("IPv4", "10.0.0.1"),
                      new WorkflowStateEntries.Pair("Port", "443"),
                      new WorkflowStateEntries.Pair("Text", "folder-A"))));
      WorkflowStateEntries localEntries = entries(List.of(), List.of());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size());
      JsonObject json = inputJson(batches.getFirst());
      assertEquals("10.0.0.1", json.get("IPv4").getAsString());
      assertEquals("443", json.get("Port").getAsString());
      assertFalse(json.has("Text"));
    }

    @Test
    void given_correlatedAndFallbackSameCombo_should_deduplicateToSingleBatch() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      List<Condition> mappers =
          List.of(
              mapper(MappingType.GLOBAL, PrimitiveType.IPv4, null),
              mapper(MappingType.GLOBAL, PrimitiveType.Port, null));

      WorkflowStateEntries globalEntries =
          entries(
              List.of(input("IPv4", "10.0.0.9"), input("Port", "8443")),
              List.of(
                  correlated(
                      "HostPort",
                      new WorkflowStateEntries.Pair("IPv4", "10.0.0.9"),
                      new WorkflowStateEntries.Pair("Port", "8443"))));
      WorkflowStateEntries localEntries = entries(List.of(), List.of());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size());
      JsonObject json = inputJson(batches.getFirst());
      assertEquals("10.0.0.9", json.get("IPv4").getAsString());
      assertEquals("8443", json.get("Port").getAsString());
    }

    @Test
    void given_sameComboFromTwoMarkedTuples_should_keepTheMarkingOfBothProducers() {
      // -------- Arrange --------
      // A RED and a PURPLE producer found the same host and port with another service: the step
      // reads host and port only, so both tuples give one combination.
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);
      List<Condition> mappers =
          List.of(
              mapper(MappingType.GLOBAL, PrimitiveType.IPv4, null),
              mapper(MappingType.GLOBAL, PrimitiveType.Port, null));
      WorkflowStateEntries.Correlated httpsTuple =
          correlated(
              "PortsScan",
              new WorkflowStateEntries.Pair("IPv4", "10.0.0.9"),
              new WorkflowStateEntries.Pair("Port", "443"),
              new WorkflowStateEntries.Pair("Text", "https"));
      httpsTuple.setMarking(MarkingPaths.single(List.of("red")));
      WorkflowStateEntries.Correlated httpTuple =
          correlated(
              "PortsScan",
              new WorkflowStateEntries.Pair("IPv4", "10.0.0.9"),
              new WorkflowStateEntries.Pair("Port", "443"),
              new WorkflowStateEntries.Pair("Text", "http"));
      httpTuple.setMarking(MarkingPaths.single(List.of("purple")));
      WorkflowStateEntries globalEntries =
          entries(
              List.of(input("IPv4", "10.0.0.9"), input("Port", "443")),
              List.of(httpsTuple, httpTuple));
      MarkingPaths bothProducers = MarkingPaths.of(List.of(List.of("red"), List.of("purple")));
      globalEntries.putMarking("IPv4", "10.0.0.9", bothProducers);
      globalEntries.putMarking("Port", "443", bothProducers);
      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalEntries);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(entries(List.of(), List.of()));

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size());
      assertTrue(
          ChainingMarkings.fromJson(batches.getFirst().inputString())
              .paths()
              .containsAll(List.of(List.of("purple"), List.of("red"))),
          "a reader holding either producer's marking sees the step");
    }

    @Test
    void given_onlyDefaultMappers_should_returnSingleBatchWithDefaults() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      List<Condition> mappers =
          List.of(
              mapper(MappingType.DEFAULT, PrimitiveType.Text, "admin"),
              mapper(MappingType.DEFAULT, PrimitiveType.Host, "worker-01"));

      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(entries(List.of(), List.of()));

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size());
      JsonObject json = inputJson(batches.getFirst());
      assertEquals("admin", json.get("Text").getAsString());
      assertEquals("worker-01", json.get("Host").getAsString());
      assertNotNull(batches.getFirst().hash());
    }

    @Test
    void given_twoMappersSharingSameSourceType_should_generateAllCombinationsWithoutDuplicates() {
      // -------- Arrange --------
      // Regression test: two input fields ("value" and "value2") both mapped from the same
      // primitive type pool used to silently collapse "swapped" combinations (e.g. value=A/
      // value2=B vs value=B/value2=A) into the same hash, dropping one and duplicating another.
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      Condition valueMapper = mapper(MappingType.LOCAL, PrimitiveType.Text, null);
      valueMapper.setKey("value");
      Condition value2Mapper = mapper(MappingType.LOCAL, PrimitiveType.Text, null);
      value2Mapper.setKey("value2");
      List<Condition> mappers = List.of(valueMapper, value2Mapper);

      WorkflowStateEntries localEntries = entries(List.of(input("Text", "key", "pass")), List.of());

      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      // 2 mappers x 2 candidate values each = 4 distinct combinations, no drops, no duplicates.
      assertEquals(4, batches.size());

      Set<String> combos =
          batches.stream()
              .map(
                  b -> {
                    Map<String, String> byKey =
                        b.usedMappers().stream()
                            .collect(
                                java.util.stream.Collectors.toMap(
                                    Condition::getKey, Condition::getValue));
                    return byKey.get("value") + ":" + byKey.get("value2");
                  })
              .collect(java.util.stream.Collectors.toSet());
      assertEquals(Set.of("key:key", "key:pass", "pass:key", "pass:pass"), combos);

      // All batch hashes are unique (no accidental collisions causing duplicate executions).
      Set<String> hashes =
          batches.stream()
              .map(ConditionService.ExecutionBatch::hash)
              .collect(java.util.stream.Collectors.toSet());
      assertEquals(4, hashes.size());
    }

    @Test
    void given_alreadyExecutedSwappedCombo_should_stillGenerateItsDistinctMirrorCombo() {
      // -------- Arrange --------
      // Even if one cross-combination (value=key/value2=pass) was already executed, its mirror
      // (value=pass/value2=key) must still be generated: they are distinct combinations, not the
      // same hash.
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      Condition valueMapper = mapper(MappingType.LOCAL, PrimitiveType.Text, null);
      valueMapper.setKey("value");
      Condition value2Mapper = mapper(MappingType.LOCAL, PrimitiveType.Text, null);
      value2Mapper.setKey("value2");
      List<Condition> mappers = List.of(valueMapper, value2Mapper);

      // Markings off: the executed combination is dropped here (on, StepService drops it)
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)).thenReturn(false);
      // Mark "value=key / value2=pass" (mapper#0="key", mapper#1="pass") as already executed.
      Map<String, String> executedCombo = new java.util.TreeMap<>();
      executedCombo.put("mapper#0", "key");
      executedCombo.put("mapper#1", "pass");
      String executedHash = hashCombo(executedCombo);

      WorkflowStateEntries localEntries =
          entries(List.of(input("Text", "key", "pass")), List.of(), Set.of(executedHash));

      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      // 4 combinations minus the 1 already executed = 3 remaining, including the mirror combo.
      assertEquals(3, batches.size());
      Set<String> combos =
          batches.stream()
              .map(
                  b -> {
                    Map<String, String> byKey =
                        b.usedMappers().stream()
                            .collect(
                                java.util.stream.Collectors.toMap(
                                    Condition::getKey, Condition::getValue));
                    return byKey.get("value") + ":" + byKey.get("value2");
                  })
              .collect(java.util.stream.Collectors.toSet());
      assertEquals(Set.of("key:key", "pass:key", "pass:pass"), combos);
    }

    @Test
    void
        given_mapperWithBothDefinedValueAndLinkedType_should_includeDefinedValueAsExtraCandidate() {
      // -------- Arrange --------
      // A mapper can have a static "defined value" set before a primitive type is linked to it.
      // Linking a type switches its mappingType away from DEFAULT, but the defined value must
      // still be used as one more candidate in the generated combinations, not discarded.
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      Condition mapperWithDefinedValue =
          mapper(MappingType.LOCAL, PrimitiveType.Text, "manual-value");
      mapperWithDefinedValue.setKey("value");
      List<Condition> mappers = List.of(mapperWithDefinedValue);

      WorkflowStateEntries localEntries =
          entries(List.of(input("Text", "pool-a", "pool-b")), List.of());

      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      // 2 values from the linked type's pool + 1 defined value = 3 distinct combinations.
      assertEquals(3, batches.size());
      Set<String> values =
          batches.stream()
              .map(b -> b.usedMappers().getFirst().getValue())
              .collect(java.util.stream.Collectors.toSet());
      assertEquals(Set.of("pool-a", "pool-b", "manual-value"), values);
    }

    @Test
    void given_mapperDefinedValueAlreadyInLinkedTypePool_should_notGenerateDuplicateCombination() {
      // -------- Arrange --------
      // If the defined value happens to already be one of the linked type's pool values, it must
      // not be added a second time (would otherwise execute the exact same effective value twice).
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      Condition mapperWithDefinedValue = mapper(MappingType.LOCAL, PrimitiveType.Text, "pool-a");
      mapperWithDefinedValue.setKey("value");
      List<Condition> mappers = List.of(mapperWithDefinedValue);

      WorkflowStateEntries localEntries =
          entries(List.of(input("Text", "pool-a", "pool-b")), List.of());

      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(2, batches.size());
      Set<String> values =
          batches.stream()
              .map(b -> b.usedMappers().getFirst().getValue())
              .collect(java.util.stream.Collectors.toSet());
      assertEquals(Set.of("pool-a", "pool-b"), values);
    }

    @Test
    void given_portMapperWithLeadingZeroScopeValue_should_preserveDistinctCandidatesAndDefault() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      Condition portMapper = mapper(MappingType.LOCAL, PrimitiveType.Port, "22");
      portMapper.setKey("portValue");
      List<Condition> mappers = List.of(portMapper);

      WorkflowStateEntries localEntries = entries(List.of(input("Port", "05", "445")), List.of());

      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localEntries);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(3, batches.size());
      Set<String> values =
          batches.stream()
              .map(b -> b.usedMappers().getFirst().getValue())
              .collect(java.util.stream.Collectors.toSet());
      assertEquals(Set.of("05", "445", "22"), values);
    }

    @Test
    void given_defaultMapperAndMissingLinkedMapper_should_generateSingleBatchWithDefaultOnly() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      List<Condition> mappers =
          List.of(
              mapper(MappingType.DEFAULT, PrimitiveType.Text, "admin"),
              mapper(MappingType.LOCAL, PrimitiveType.Host, null));

      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(entries(List.of(), List.of()));

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size());
      JsonObject json = inputJson(batches.getFirst());
      assertEquals("admin", json.get("Text").getAsString());
      assertFalse(json.has("Host"));

      Condition textMapper =
          batches.getFirst().usedMappers().stream()
              .filter(mapper -> "Text".equals(mapper.getKey()))
              .findFirst()
              .orElseThrow();
      Condition hostMapper =
          batches.getFirst().usedMappers().stream()
              .filter(mapper -> "Host".equals(mapper.getKey()))
              .findFirst()
              .orElseThrow();
      assertEquals("admin", textMapper.getValue());
      assertNull(hostMapper.getValue());
    }

    @Test
    void given_allLinkedMappersMissingValues_should_generateSingleEmptyInputBatch() {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      List<Condition> mappers =
          List.of(
              mapper(MappingType.LOCAL, PrimitiveType.IPv4, null),
              mapper(MappingType.GLOBAL, PrimitiveType.Port, null));

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(entries(List.of(), List.of()));
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(entries(List.of(), List.of()));

      // -------- Act --------
      List<ConditionService.ExecutionBatch> batches =
          conditionService.prepareInputsForStepExecution(stepTemplate, workflowRun, mappers);

      // -------- Assert --------
      assertEquals(1, batches.size());
      JsonObject json = inputJson(batches.getFirst());
      assertEquals(0, json.size());
      assertEquals(2, batches.getFirst().usedMappers().size());
      assertTrue(
          batches.getFirst().usedMappers().stream().allMatch(mapper -> mapper.getValue() == null));
    }
  }

  /* ============================================================
   * checkCondition — DEPEND_ON evaluation
   * ============================================================ */
  @Nested
  class CheckConditionDependOn {

    @Test
    void given_dependOnConditionSatisfied_should_returnDirectBatch() throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();
      String workflowId = UUID.randomUUID().toString();
      String dependentStepTemplateId = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);
      when(workflowRun.getId()).thenReturn(workflowId);

      Condition dependOnCondition = new Condition();
      dependOnCondition.setType(ConditionType.DEPEND_ON);
      dependOnCondition.setValue(dependentStepTemplateId);

      doReturn(List.of(dependOnCondition)).when(conditionService).findAllConditionsByStepId(stepId);
      when(stepRepository.existsByStepTemplateIdAndWorkflowId(dependentStepTemplateId, workflowId))
          .thenReturn(true);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertEquals(1, result.size());
      assertEquals("{\"in\":1}", result.getFirst().inputString());
    }

    @Test
    void given_dependOnConditionNotSatisfied_should_returnEmptyList() throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();
      String workflowId = UUID.randomUUID().toString();
      String dependentStepTemplateId = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);
      when(workflowRun.getId()).thenReturn(workflowId);

      Condition dependOnCondition = new Condition();
      dependOnCondition.setType(ConditionType.DEPEND_ON);
      dependOnCondition.setValue(dependentStepTemplateId);

      doReturn(List.of(dependOnCondition)).when(conditionService).findAllConditionsByStepId(stepId);
      when(stepRepository.existsByStepTemplateIdAndWorkflowId(dependentStepTemplateId, workflowId))
          .thenReturn(false);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertTrue(result.isEmpty());
    }

    @Test
    void given_dependOnConditionWithNullValue_should_returnEmptyList() throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();
      when(stepTemplate.getId()).thenReturn(stepId);

      Condition dependOnCondition = new Condition();
      dependOnCondition.setType(ConditionType.DEPEND_ON);
      dependOnCondition.setValue(null);

      doReturn(List.of(dependOnCondition)).when(conditionService).findAllConditionsByStepId(stepId);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertTrue(result.isEmpty());
    }

    @Test
    void given_dependOnConditionWithBlankValue_should_returnEmptyList() throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();
      when(stepTemplate.getId()).thenReturn(stepId);

      Condition dependOnCondition = new Condition();
      dependOnCondition.setType(ConditionType.DEPEND_ON);
      dependOnCondition.setValue("   ");

      doReturn(List.of(dependOnCondition)).when(conditionService).findAllConditionsByStepId(stepId);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertTrue(result.isEmpty());
    }

    @Test
    void given_dependOnParentStillRunning_should_returnEmptyList() throws ChainingException {
      // -------- Arrange --------
      // The parent step has a run step that is READY or RUN: it was launched, it has not ended.
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();
      String workflowId = UUID.randomUUID().toString();
      String dependentStepTemplateId = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);
      when(workflowRun.getId()).thenReturn(workflowId);

      Condition dependOnCondition = new Condition();
      dependOnCondition.setType(ConditionType.DEPEND_ON);
      dependOnCondition.setValue(dependentStepTemplateId);

      doReturn(List.of(dependOnCondition)).when(conditionService).findAllConditionsByStepId(stepId);
      when(stepRepository.existsByStepTemplateIdAndWorkflowId(dependentStepTemplateId, workflowId))
          .thenReturn(true);
      when(stepRepository.existsUnfinishedByStepTemplateIdAndWorkflowRunId(
              dependentStepTemplateId, workflowId))
          .thenReturn(true);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertTrue(result.isEmpty());
    }

    @Test
    void given_dependOnParentTargetStillDelayed_should_returnEmptyList() throws ChainingException {
      // -------- Arrange --------
      // Every run step of the parent has ended, but a target held back by the rate limit waits in
      // the delay queue: the parent has not ended on every target. The query reads both in one
      // statement (see StepUnfinishedQueryIntegrationTest).
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();
      String workflowId = UUID.randomUUID().toString();
      String dependentStepTemplateId = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);
      when(workflowRun.getId()).thenReturn(workflowId);

      Condition dependOnCondition = new Condition();
      dependOnCondition.setType(ConditionType.DEPEND_ON);
      dependOnCondition.setValue(dependentStepTemplateId);

      doReturn(List.of(dependOnCondition)).when(conditionService).findAllConditionsByStepId(stepId);
      when(stepRepository.existsByStepTemplateIdAndWorkflowId(dependentStepTemplateId, workflowId))
          .thenReturn(true);
      when(stepRepository.existsUnfinishedByStepTemplateIdAndWorkflowRunId(
              dependentStepTemplateId, workflowId))
          .thenReturn(true);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertTrue(result.isEmpty());
    }

    @Test
    void given_multipleDependOnConditions_allSatisfied_should_returnDirectBatch()
        throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();
      String workflowId = UUID.randomUUID().toString();
      String dep1 = UUID.randomUUID().toString();
      String dep2 = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);
      when(workflowRun.getId()).thenReturn(workflowId);

      Condition cond1 = new Condition();
      cond1.setType(ConditionType.DEPEND_ON);
      cond1.setValue(dep1);

      Condition cond2 = new Condition();
      cond2.setType(ConditionType.DEPEND_ON);
      cond2.setValue(dep2);

      doReturn(List.of(cond1, cond2)).when(conditionService).findAllConditionsByStepId(stepId);
      when(stepRepository.existsByStepTemplateIdAndWorkflowId(dep1, workflowId)).thenReturn(true);
      when(stepRepository.existsByStepTemplateIdAndWorkflowId(dep2, workflowId)).thenReturn(true);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertEquals(1, result.size());
      assertEquals("{\"in\":1}", result.getFirst().inputString());
    }

    @Test
    void given_multipleDependOnConditions_oneFails_should_returnEmptyList()
        throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();
      String workflowId = UUID.randomUUID().toString();
      String dep1 = UUID.randomUUID().toString();
      String dep2 = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);
      when(workflowRun.getId()).thenReturn(workflowId);

      Condition cond1 = new Condition();
      cond1.setType(ConditionType.DEPEND_ON);
      cond1.setValue(dep1);

      Condition cond2 = new Condition();
      cond2.setType(ConditionType.DEPEND_ON);
      cond2.setValue(dep2);

      doReturn(List.of(cond1, cond2)).when(conditionService).findAllConditionsByStepId(stepId);
      when(stepRepository.existsByStepTemplateIdAndWorkflowId(dep1, workflowId)).thenReturn(true);
      when(stepRepository.existsByStepTemplateIdAndWorkflowId(dep2, workflowId)).thenReturn(false);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertTrue(result.isEmpty());
    }
  }

  /* ============================================================
   * checkCondition — FILTER evaluation (EQ conditions)
   * ============================================================ */
  @Nested
  class CheckConditionFilterEq {

    private WorkflowStateEntries buildWorkflowState(WorkflowStateEntries entries) {
      return entries;
    }

    private WorkflowStateEntries buildStateEntriesJson(String key, Set<String> values) {
      WorkflowStateEntries entries = WorkflowStateEntries.empty();
      entries.getInputByKey(key).getValues().addAll(values);
      return entries;
    }

    private WorkflowStateEntries buildEmptyStateEntriesJson() {
      return WorkflowStateEntries.empty();
    }

    @Test
    void given_eqFilterMatchingGlobalState_should_returnDirectBatch() throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);

      Condition eqCondition = new Condition();
      eqCondition.setType(ConditionType.EQ);
      eqCondition.setKeyTypes(List.of(PrimitiveType.IPv4));
      eqCondition.setValue("10.0.0.1");

      doReturn(List.of(eqCondition)).when(conditionService).findAllConditionsByStepId(stepId);

      WorkflowStateEntries globalState =
          buildWorkflowState(buildStateEntriesJson("IPv4", Set.of("10.0.0.1")));
      WorkflowStateEntries localState = buildWorkflowState(buildEmptyStateEntriesJson());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalState);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localState);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertEquals(1, result.size());
      assertEquals("{\"in\":1}", result.getFirst().inputString());
      // Filters read input values only: neither tuples nor execution hashes are loaded (ADR-011)
      verify(workflowStateService)
          .loadGlobalEntries(eq(workflowRun), eq(Set.of("IPv4")), eq(false));
      verify(workflowStateService)
          .loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), eq(Set.of("IPv4")), eq(false), eq(false));
    }

    @Test
    void given_eqFilterNotMatchingGlobalState_should_returnEmptyList() throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);

      Condition eqCondition = new Condition();
      eqCondition.setType(ConditionType.EQ);
      eqCondition.setKeyTypes(List.of(PrimitiveType.IPv4));
      eqCondition.setValue("10.0.0.1");

      doReturn(List.of(eqCondition)).when(conditionService).findAllConditionsByStepId(stepId);

      WorkflowStateEntries globalState =
          buildWorkflowState(buildStateEntriesJson("IPv4", Set.of("192.168.0.1")));
      WorkflowStateEntries localState = buildWorkflowState(buildEmptyStateEntriesJson());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalState);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localState);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertTrue(result.isEmpty());
    }

    @Test
    void given_eqFilterMatchingLocalState_should_returnDirectBatch() throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);

      Condition eqCondition = new Condition();
      eqCondition.setType(ConditionType.EQ);
      eqCondition.setKeyTypes(List.of(PrimitiveType.IPv4));
      eqCondition.setValue("10.0.0.1");

      doReturn(List.of(eqCondition)).when(conditionService).findAllConditionsByStepId(stepId);

      WorkflowStateEntries globalState = buildWorkflowState(buildEmptyStateEntriesJson());
      WorkflowStateEntries localState =
          buildWorkflowState(buildStateEntriesJson("IPv4", Set.of("10.0.0.1")));

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalState);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localState);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertEquals(1, result.size());
    }

    @Test
    void given_eqFilterWithNullGlobalState_should_handleGracefully() throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);

      Condition eqCondition = new Condition();
      eqCondition.setType(ConditionType.EQ);
      eqCondition.setKeyTypes(List.of(PrimitiveType.IPv4));
      eqCondition.setValue("10.0.0.1");

      doReturn(List.of(eqCondition)).when(conditionService).findAllConditionsByStepId(stepId);

      WorkflowStateEntries localState =
          buildWorkflowState(buildStateEntriesJson("IPv4", Set.of("10.0.0.1")));

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(null);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localState);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertEquals(1, result.size());
    }

    private MarkingDefinition markingDefinition(String id, String type, int order) {
      MarkingDefinition definition = new MarkingDefinition();
      definition.setId(id);
      definition.setType(type);
      definition.setOrder(order);
      return definition;
    }

    private Condition ipv4Equals(String value) {
      Condition condition = new Condition();
      condition.setType(ConditionType.EQ);
      condition.setKeyTypes(List.of(PrimitiveType.IPv4));
      condition.setValue(value);
      return condition;
    }

    /** One pool holding the given IPv4 values, each under the marking ids given for it. */
    private WorkflowStateEntries ipv4Pool(Map<String, List<String>> markingsByValue) {
      WorkflowStateEntries pool = buildStateEntriesJson("IPv4", markingsByValue.keySet());
      markingsByValue.forEach(
          (value, markings) -> pool.putMarking("IPv4", value, MarkingPaths.single(markings)));
      return pool;
    }

    /** Runs the step gated by {@code filter} over the two pools and returns its marking paths. */
    private List<List<String>> markingOfStepOpenedBy(
        Condition filter,
        WorkflowStateEntries localState,
        WorkflowStateEntries globalState,
        List<MarkingDefinition> definitions)
        throws ChainingException {
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);
      String stepId = UUID.randomUUID().toString();
      when(stepTemplate.getId()).thenReturn(stepId);
      when(workflowRun.getTenant()).thenReturn(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      doReturn(List.of(filter)).when(conditionService).findAllConditionsByStepId(stepId);
      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalState);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localState);
      when(markingDefinitionService.findAllByIds(anyCollection(), eq(Tenant.DEFAULT_TENANT_UUID)))
          .thenReturn(definitions);

      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      assertEquals(1, result.size());
      assertTrue(result.get(0).inputString().contains("\"in\":1"));
      return ChainingMarkings.fromJson(result.get(0).inputString()).paths();
    }

    @Test
    void given_eqFilterOpenedByOneMarkedValue_should_carryOnlyItsMarking()
        throws ChainingException {
      // -------- Arrange --------
      WorkflowStateEntries localState = ipv4Pool(Map.of("10.0.0.1", List.of("red")));
      // Read by the filter but never matching: it opens nothing, so its marking stays out.
      WorkflowStateEntries globalState = ipv4Pool(Map.of("10.0.0.2", List.of("amber")));

      // -------- Act --------
      List<List<String>> markings =
          markingOfStepOpenedBy(ipv4Equals("10.0.0.1"), localState, globalState, List.of());

      // -------- Assert --------
      assertEquals(List.of(List.of("red")), markings);
    }

    @Test
    void given_redAndGreenValuesThatBothOpenTheFilter_should_takeGreen() throws ChainingException {
      // -------- Arrange --------
      WorkflowStateEntries localState = ipv4Pool(Map.of("10.0.0.1", List.of("tlp-red")));
      WorkflowStateEntries globalState = ipv4Pool(Map.of("10.0.0.1", List.of("tlp-green")));
      List<MarkingDefinition> definitions =
          List.of(markingDefinition("tlp-green", "TLP", 1), markingDefinition("tlp-red", "TLP", 4));

      // -------- Act --------
      List<List<String>> markings =
          markingOfStepOpenedBy(ipv4Equals("10.0.0.1"), localState, globalState, definitions);

      // -------- Assert --------
      // The GREEN value opens the step on its own: a GREEN reader sees what follows.
      assertEquals(List.of(List.of("tlp-green")), markings);
    }

    @Test
    void given_onlyTheRedValueOpensTheFilter_should_keepRed() throws ChainingException {
      // -------- Arrange --------
      WorkflowStateEntries localState = ipv4Pool(Map.of("10.0.0.1", List.of("tlp-red")));
      WorkflowStateEntries globalState = ipv4Pool(Map.of("10.0.0.2", List.of("tlp-green")));
      List<MarkingDefinition> definitions =
          List.of(markingDefinition("tlp-green", "TLP", 1), markingDefinition("tlp-red", "TLP", 4));

      // -------- Act --------
      List<List<String>> markings =
          markingOfStepOpenedBy(ipv4Equals("10.0.0.1"), localState, globalState, definitions);

      // -------- Assert --------
      // A GREEN value is there but opens nothing: lowering would hide that a RED scan gated it.
      assertEquals(List.of(List.of("tlp-red")), markings);
    }

    @Test
    void given_valuesOfUnrelatedMarkingsThatEachOpenTheFilter_should_keepBothAsPaths()
        throws ChainingException {
      // -------- Arrange --------
      WorkflowStateEntries localState = ipv4Pool(Map.of("10.0.0.1", List.of("tlp-green")));
      WorkflowStateEntries globalState = ipv4Pool(Map.of("10.0.0.1", List.of("pap-green")));
      List<MarkingDefinition> definitions =
          List.of(
              markingDefinition("tlp-green", "TLP", 1), markingDefinition("pap-green", "PAP", 1));

      // -------- Act --------
      List<List<String>> markings =
          markingOfStepOpenedBy(ipv4Equals("10.0.0.1"), localState, globalState, definitions);

      // -------- Assert --------
      // Neither is below the other and each is enough: a reader of either sees the step (ADR-027).
      assertEquals(List.of(List.of("pap-green"), List.of("tlp-green")), markings);
    }

    @Test
    void given_filterThatNeedsValuesOfUnrelatedMarkingsTogether_should_takeThemAll()
        throws ChainingException {
      // -------- Arrange --------
      Condition both = new Condition();
      both.setType(ConditionType.AND);
      both.setConditionChildren(List.of(ipv4Equals("10.0.0.1"), ipv4Equals("10.0.0.2")));
      WorkflowStateEntries localState = ipv4Pool(Map.of("10.0.0.1", List.of("tlp-green")));
      WorkflowStateEntries globalState = ipv4Pool(Map.of("10.0.0.2", List.of("pap-green")));
      List<MarkingDefinition> definitions =
          List.of(
              markingDefinition("tlp-green", "TLP", 1), markingDefinition("pap-green", "PAP", 1));

      // -------- Act --------
      List<List<String>> markings =
          markingOfStepOpenedBy(both, localState, globalState, definitions);

      // -------- Assert --------
      assertEquals(List.of(List.of("pap-green", "tlp-green")), markings);
    }

    @Test
    void given_eqFilterReadingUnmarkedValues_should_leaveTheInputAsIs() throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);
      String stepId = UUID.randomUUID().toString();
      when(stepTemplate.getId()).thenReturn(stepId);

      Condition eqCondition = new Condition();
      eqCondition.setType(ConditionType.EQ);
      eqCondition.setKeyTypes(List.of(PrimitiveType.IPv4));
      eqCondition.setValue("10.0.0.1");
      doReturn(List.of(eqCondition)).when(conditionService).findAllConditionsByStepId(stepId);
      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(WorkflowStateEntries.empty());
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(buildWorkflowState(buildStateEntriesJson("IPv4", Set.of("10.0.0.1"))));

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertEquals(1, result.size());
      assertEquals("{\"in\":1}", result.get(0).inputString());
    }

    @Test
    void given_eqFilterWithKeyNotInState_should_returnEmptyList() throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);

      Condition eqCondition = new Condition();
      eqCondition.setType(ConditionType.EQ);
      eqCondition.setKeyTypes(List.of(PrimitiveType.IPv4));
      eqCondition.setValue("10.0.0.1");

      doReturn(List.of(eqCondition)).when(conditionService).findAllConditionsByStepId(stepId);

      // State has a different key — IPv4 won't be found
      WorkflowStateEntries globalState =
          buildWorkflowState(buildStateEntriesJson("Portscan", Set.of("445")));
      WorkflowStateEntries localState = buildWorkflowState(buildEmptyStateEntriesJson());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalState);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localState);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertTrue(result.isEmpty());
    }

    @Test
    void given_eqFilterWithMultipleValues_oneMatching_should_returnDirectBatch()
        throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);

      Condition eqCondition = new Condition();
      eqCondition.setType(ConditionType.EQ);
      eqCondition.setKeyTypes(List.of(PrimitiveType.IPv4));
      eqCondition.setValue("10.0.0.1");

      doReturn(List.of(eqCondition)).when(conditionService).findAllConditionsByStepId(stepId);

      WorkflowStateEntries globalState =
          buildWorkflowState(
              buildStateEntriesJson("IPv4", Set.of("192.168.0.1", "10.0.0.1", "172.16.0.1")));
      WorkflowStateEntries localState = buildWorkflowState(buildEmptyStateEntriesJson());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalState);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localState);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertEquals(1, result.size());
    }

    @Test
    void given_eqFilterSatisfied_andNoMappers_should_returnDirectBatchWithOriginalInput()
        throws ChainingException {
      // -------- Arrange --------
      Step stepTemplate = mock(Step.class);
      Workflow workflowRun = mock(Workflow.class);

      String stepId = UUID.randomUUID().toString();

      when(stepTemplate.getId()).thenReturn(stepId);

      Condition eqCondition = new Condition();
      eqCondition.setType(ConditionType.EQ);
      eqCondition.setKeyTypes(List.of(PrimitiveType.IPv4));
      eqCondition.setValue("10.0.0.1");

      doReturn(List.of(eqCondition)).when(conditionService).findAllConditionsByStepId(stepId);

      WorkflowStateEntries globalState =
          buildWorkflowState(buildStateEntriesJson("IPv4", Set.of("10.0.0.1")));
      WorkflowStateEntries localState = buildWorkflowState(buildEmptyStateEntriesJson());

      when(workflowStateService.loadGlobalEntries(eq(workflowRun), anyCollection(), anyBoolean()))
          .thenReturn(globalState);
      when(workflowStateService.loadLocalEntries(
              eq(stepTemplate), eq(workflowRun), anyCollection(), anyBoolean(), anyBoolean()))
          .thenReturn(localState);

      // -------- Act --------
      List<ConditionService.ExecutionBatch> result =
          conditionService.checkCondition(stepTemplate, workflowRun, "{\"in\":1}");

      // -------- Assert --------
      assertNotNull(result);
      assertEquals(1, result.size());
      assertEquals("{\"in\":1}", result.getFirst().inputString());
      assertTrue(result.getFirst().usedMappers().isEmpty());
    }
  }

  /* ============================================================
   * deleteAllConditionsByStepId
   * ============================================================ */
  @Nested
  class DeleteAllConditionsByStepId {

    @Test
    void shouldDoNothing_whenNoConditionLinkedToStep() {
      String stepId = UUID.randomUUID().toString();
      when(conditionRepository.findAllLinkedToStepId(stepId)).thenReturn(List.of());

      conditionService.deleteAllConditionsByStepId(stepId);

      verify(conditionRepository).findAllLinkedToStepId(stepId);
      verify(conditionRepository, never()).save(any());
      verify(conditionRepository, never()).delete(any());
    }

    @Test
    void shouldDeleteCondition_whenUnlinkedAndNoStepFromAndNoRemainingLinks() {
      String removedStepId = "step-A";

      Condition condition = new Condition();
      Step stepA = new Step();
      stepA.setId(removedStepId);
      conditionService.linkToStep(condition, stepA, true);

      when(conditionRepository.findAllLinkedToStepId(removedStepId)).thenReturn(List.of(condition));
      when(conditionRepository.save(any(Condition.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));

      conditionService.deleteAllConditionsByStepId(removedStepId);

      verify(conditionRepository).save(condition);
      verify(conditionRepository).delete(condition);
      assertTrue(condition.getConditionSteps().isEmpty());
    }

    @Test
    void shouldKeepCondition_whenStillLinkedToAnotherStep() {
      String removedStepId = "step-A";

      Condition condition = new Condition();
      Step stepA = new Step();
      stepA.setId(removedStepId);
      Step stepB = new Step();
      stepB.setId("step-B");
      conditionService.linkToStep(condition, stepA, true);
      conditionService.linkToStep(condition, stepB, false);

      when(conditionRepository.findAllLinkedToStepId(removedStepId)).thenReturn(List.of(condition));
      when(conditionRepository.save(any(Condition.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));

      conditionService.deleteAllConditionsByStepId(removedStepId);

      verify(conditionRepository).save(condition);
      verify(conditionRepository, never()).delete(any());
      assertEquals(1, condition.getConditionSteps().size());
      assertEquals("step-B", condition.getConditionSteps().getFirst().getStep().getId());
    }

    @Test
    void shouldLeaveExcludedConditionUntouched_whenInExclusionList() {
      String removedStepId = "step-A";

      Condition condition = new Condition();
      condition.setId("cond-excluded");
      Step stepA = new Step();
      stepA.setId(removedStepId);
      conditionService.linkToStep(condition, stepA, true);

      when(conditionRepository.findAllLinkedToStepId(removedStepId)).thenReturn(List.of(condition));

      conditionService.deleteAllConditionsByStepId(removedStepId, List.of("cond-excluded"));

      // Untouched means untouched: not unlinked, not saved, not deleted. Unlinking a preserved node
      // and saving it is what left a surviving parent pointing at a deleted child, failing the step
      // merge with ObjectDeletedException.
      verify(conditionRepository, never()).save(any());
      verify(conditionRepository, never()).delete(any());
      assertEquals(1, condition.getConditionSteps().size());
      assertEquals(removedStepId, condition.getConditionSteps().getFirst().getStep().getId());
    }

    @Test
    void shouldLeaveTheChildrenOfAnExcludedConditionUntouched_whenOnlyItsRootIsNamed() {
      String removedStepId = "step-A";
      Step stepA = new Step();
      stepA.setId(removedStepId);

      // createConditionTree links EVERY node of an event's tree to the step, but the caller only
      // ever
      // names the ROOT it keeps, so the child's preservation has to be derived from its parent
      // chain.
      Condition root = new Condition();
      root.setId("cond-root");
      Condition child = new Condition();
      child.setId("cond-child");
      child.setConditionParent(root);
      root.setConditionChildren(List.of(child));
      conditionService.linkToStep(root, stepA, true);
      conditionService.linkToStep(child, stepA, false);

      when(conditionRepository.findAllLinkedToStepId(removedStepId))
          .thenReturn(List.of(root, child));

      conditionService.deleteAllConditionsByStepId(removedStepId, List.of("cond-root"));

      verify(conditionRepository, never()).save(any());
      verify(conditionRepository, never()).delete(any());
      assertEquals(1, child.getConditionSteps().size());
    }

    @Test
    void shouldTerminate_whenACorruptedParentChainFormsACycle() {
      String removedStepId = "step-A";
      Step stepA = new Step();
      stepA.setId(removedStepId);

      // Corrupted data: two conditions each claiming the other as parent. The preservation walk
      // must terminate instead of looping forever, and neither matches the exclusion list.
      Condition a = new Condition();
      a.setId("cond-a");
      Condition b = new Condition();
      b.setId("cond-b");
      a.setConditionParent(b);
      b.setConditionParent(a);
      conditionService.linkToStep(a, stepA, true);
      conditionService.linkToStep(b, stepA, false);

      when(conditionRepository.findAllLinkedToStepId(removedStepId)).thenReturn(List.of(a, b));
      when(conditionRepository.save(any(Condition.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));

      conditionService.deleteAllConditionsByStepId(removedStepId, List.of("cond-unrelated"));

      verify(conditionRepository, times(2)).save(any(Condition.class));
    }

    @Test
    void shouldNotPreserveACondition_whenItHasNoIdYet() {
      String removedStepId = "step-A";
      Step stepA = new Step();
      stepA.setId(removedStepId);

      // A condition with no id was never persisted, so no caller can have named it as preserved.
      Condition condition = new Condition();
      conditionService.linkToStep(condition, stepA, true);

      when(conditionRepository.findAllLinkedToStepId(removedStepId)).thenReturn(List.of(condition));
      when(conditionRepository.save(any(Condition.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));

      conditionService.deleteAllConditionsByStepId(removedStepId, List.of("cond-excluded"));

      verify(conditionRepository).delete(condition);
    }

    @Test
    void shouldTolerateANullEntryInTheExclusionList() {
      String removedStepId = "step-A";

      Condition condition = new Condition();
      condition.setId("cond-deleted");
      Step stepA = new Step();
      stepA.setId(removedStepId);
      conditionService.linkToStep(condition, stepA, true);

      when(conditionRepository.findAllLinkedToStepId(removedStepId)).thenReturn(List.of(condition));
      when(conditionRepository.save(any(Condition.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));

      conditionService.deleteAllConditionsByStepId(
          removedStepId, Arrays.asList(null, "cond-other"));

      verify(conditionRepository).delete(condition);
    }
  }

  /* ============================================================
   * linkExistingConditionsToStep
   * ============================================================ */
  @Nested
  class LinkExistingConditionsToStep {

    @Test
    void shouldLinkAllExistingRootConditionsToStep() {
      Step step = new Step();
      step.setId("step-1");
      Tenant tenant = new Tenant();
      tenant.setId("tenant-1");
      step.setTenant(tenant);

      Condition root1 = new Condition();
      root1.setId("c-1");
      Condition root2 = new Condition();
      root2.setId("c-2");

      when(conditionRepository.findByIdAndTenantId("c-1", "tenant-1"))
          .thenReturn(Optional.of(root1));
      when(conditionRepository.findByIdAndTenantId("c-2", "tenant-1"))
          .thenReturn(Optional.of(root2));

      conditionService.linkExistingConditionsToStep(step, List.of("c-1", "c-2"));

      verify(conditionRepository).save(root1);
      verify(conditionRepository).save(root2);
      assertEquals(1, root1.getConditionSteps().size());
      assertEquals("step-1", root1.getConditionSteps().getFirst().getStep().getId());
      assertEquals(1, root2.getConditionSteps().size());
      assertEquals("step-1", root2.getConditionSteps().getFirst().getStep().getId());
    }

    @Test
    void shouldDoNothing_whenConditionIdsAreEmpty() {
      Step step = new Step();
      step.setId("step-1");

      conditionService.linkExistingConditionsToStep(step, List.of());

      verify(conditionRepository, never()).findById(anyString());
      verify(conditionRepository, never()).findByIdAndTenantId(anyString(), anyString());
      verify(conditionRepository, never()).save(any());
    }
  }

  /* ============================================================
   * Condition value format validation
   * ============================================================ */
  @Nested
  @DisplayName("Condition value format validation")
  class ConditionValueFormatValidation {

    private EventInput eventWith(ConditionCreateInput... conditions) {
      return EventInput.builder()
          .name("event")
          .description("desc")
          .workflowId("wf-1")
          .conditions(List.of(conditions))
          .build();
    }

    private ConditionCreateInput condition(
        ConditionType type, PrimitiveType keyType, String value) {
      ConditionCreateInput input = new ConditionCreateInput();
      input.setTemporaryId("tmp-root");
      input.setType(type);
      input.setKey("port");
      input.setKeyTypes(keyType == null ? null : List.of(keyType));
      input.setValue(value);
      return input;
    }

    private void acceptOnCreate(EventInput input) {
      when(conditionRepository.save(any(Condition.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));
      assertDoesNotThrow(() -> conditionService.createConditionTree(input));
    }

    @Test
    @DisplayName("should reject a malformed operand on create")
    void given_malformedEqualityOperand_should_rejectOnCreate() {
      // Arrange - 99999 is out of the port range, so the condition could never match
      EventInput input = eventWith(condition(ConditionType.EQ, PrimitiveType.Port, "99999"));

      // Act
      BadRequestException exception =
          assertThrows(
              BadRequestException.class, () -> conditionService.createConditionTree(input));

      // Assert - the message names the offending condition so it can be found in the editor
      assertTrue(exception.getMessage().contains("port"));
      assertTrue(exception.getMessage().contains("99999"));
    }

    @Test
    @DisplayName("should reject a malformed operand on update")
    void given_malformedEqualityOperand_should_rejectOnUpdate() {
      // Arrange - the update path replaces the whole tree, so every operand is rewritten
      EventInput input = eventWith(condition(ConditionType.EQ, PrimitiveType.IPv4, "not-an-ip"));

      // Act & Assert
      assertThrows(
          BadRequestException.class, () -> conditionService.updateConditionTree("root-1", input));
      // The guard runs before the root is loaded, so nothing is read or written
      verify(conditionRepository, never()).save(any());
    }

    @Test
    @DisplayName("should reject a non numeric operand on a numeric operator")
    void given_nonNumericOperandOnComparison_should_reject() {
      // Arrange - GT is always compared with Double.parseDouble, whatever the type
      EventInput input = eventWith(condition(ConditionType.GT, PrimitiveType.Port, "many"));

      // Act & Assert
      assertThrows(BadRequestException.class, () -> conditionService.createConditionTree(input));
    }

    @Test
    @DisplayName("should accept a partial operand on a substring operator")
    void given_partialOperandOnContains_should_accept() {
      // Arrange - IN splits on commas then matches with contains, so 44 legitimately matches 445
      acceptOnCreate(eventWith(condition(ConditionType.IN, PrimitiveType.Port, "44")));
    }

    @Test
    @DisplayName("should accept a valueless operand on a unary operator")
    void given_unaryOperator_should_acceptMissingValue() {
      // Arrange - IS_NULL carries no operand at all
      acceptOnCreate(eventWith(condition(ConditionType.IS_NULL, PrimitiveType.Port, null)));
    }

    @Test
    @DisplayName("should not inspect the operand of a grouping node")
    void given_groupingNode_should_ignoreValue() {
      // Arrange - AND is a tree node, its value is never compared to anything
      acceptOnCreate(eventWith(condition(ConditionType.AND, PrimitiveType.Port, "not-a-port")));
    }

    @Test
    @DisplayName("should accept any operand on a type that constrains no format")
    void given_typeWithoutFormatRule_should_acceptAnyValue() {
      // Arrange - free text has no format to violate
      acceptOnCreate(eventWith(condition(ConditionType.EQ, PrimitiveType.Text, "anything goes")));
    }

    @Test
    @DisplayName("should fall back to text when no key type is declared")
    void given_noKeyType_should_acceptAnyValue() {
      // Arrange - an absent key type is persisted as Text, so the guard must resolve it the same
      // way rather than read the raw list and validate against the wrong type
      acceptOnCreate(eventWith(condition(ConditionType.EQ, null, "anything goes")));
    }
  }

  /* ============================================================
   * createConditionTree
   * ============================================================ */
  @Nested
  class CreateConditionTree {

    @Test
    void shouldCreateRootAndChildrenAndLinkSteps() {
      String workflowId = "wf-1";
      String linkedStepId = "linked-step";

      ConditionCreateInput rootInput = new ConditionCreateInput();
      rootInput.setTemporaryId("tmp-root");
      rootInput.setType(ConditionType.AND);

      ConditionCreateInput childInput = new ConditionCreateInput();
      childInput.setTemporaryId("tmp-child");
      childInput.setTemporaryIdConditionParent("tmp-root");
      childInput.setType(ConditionType.EQ);
      childInput.setKeyTypes(List.of(PrimitiveType.Port));
      childInput.setValue("445");

      EventInput input =
          EventInput.builder()
              .name("event-1")
              .description("desc-1")
              .workflowId(workflowId)
              .conditions(List.of(rootInput, childInput))
              .stepIds(List.of(linkedStepId))
              .build();

      Step linkedStep = new Step();
      linkedStep.setId(linkedStepId);

      when(stepRepository.findAllByIdInTenant(List.of(linkedStepId), Tenant.DEFAULT_TENANT_UUID))
          .thenReturn(List.of(linkedStep));
      when(conditionRepository.save(any(Condition.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));

      Condition createdRoot = conditionService.createConditionTree(input);

      assertNotNull(createdRoot);
      assertEquals("event-1", createdRoot.getName());
      assertEquals("desc-1", createdRoot.getDescription());
      assertEquals(workflowId, createdRoot.getWorkflowId());
      assertEquals(ConditionType.AND, createdRoot.getType());
      assertEquals(1, createdRoot.getConditionChildren().size());

      verify(stepRepository).findAllByIdInTenant(List.of(linkedStepId), Tenant.DEFAULT_TENANT_UUID);

      Condition savedChild = createdRoot.getConditionChildren().getFirst();
      assertEquals("445", savedChild.getValue());
      assertEquals(workflowId, savedChild.getWorkflowId());
      assertNotNull(savedChild.getConditionParent());
    }
  }

  /* ============================================================
   * updateConditionTree
   * ============================================================ */
  @Nested
  class UpdateConditionTree {

    @Test
    void shouldUpdateRootAndRebuildChildrenAndLinks() {
      String rootId = "root-1";
      String workflowId = "wf-new";
      String linkedStepId = "linked-step";

      Condition existingRoot = new Condition();
      existingRoot.setId(rootId);
      existingRoot.setName("old-name");
      existingRoot.setDescription("old-desc");
      existingRoot.setWorkflowId("wf-old");
      existingRoot.setType(ConditionType.OR);
      existingRoot.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));

      Condition oldChild = new Condition();
      oldChild.setConditionParent(existingRoot);
      existingRoot.getConditionChildren().add(oldChild);

      Step oldLinkedStep = new Step();
      oldLinkedStep.setId("old-linked-step");
      conditionService.linkToStep(oldChild, oldLinkedStep, true);

      ConditionCreateInput rootInput = new ConditionCreateInput();
      rootInput.setTemporaryId("tmp-root");
      rootInput.setType(ConditionType.AND);

      ConditionCreateInput childInput = new ConditionCreateInput();
      childInput.setTemporaryId("tmp-child");
      childInput.setTemporaryIdConditionParent("tmp-root");
      childInput.setType(ConditionType.EQ);
      childInput.setKeyTypes(List.of(PrimitiveType.Text));
      childInput.setValue("ok");

      EventInput input =
          EventInput.builder()
              .name("new-name")
              .description("new-desc")
              .workflowId(workflowId)
              .conditions(List.of(rootInput, childInput))
              .stepIds(List.of(linkedStepId))
              .build();

      Step linkedStep = new Step();
      linkedStep.setId(linkedStepId);

      when(conditionRepository.findById(rootId)).thenReturn(Optional.of(existingRoot));
      when(stepRepository.findAllByIdInTenant(List.of(linkedStepId), Tenant.DEFAULT_TENANT_UUID))
          .thenReturn(List.of(linkedStep));
      when(conditionRepository.save(any(Condition.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));

      Condition updated = conditionService.updateConditionTree(rootId, input);

      assertEquals("new-name", updated.getName());
      assertEquals("new-desc", updated.getDescription());
      assertEquals(workflowId, updated.getWorkflowId());
      assertEquals(ConditionType.AND, updated.getType());
      assertEquals(1, updated.getConditionChildren().size());
      assertEquals("ok", updated.getConditionChildren().getFirst().getValue());
      assertEquals(workflowId, updated.getConditionChildren().getFirst().getWorkflowId());

      verify(conditionRepository, atLeast(2)).save(any(Condition.class));
    }

    @Test
    void shouldThrowWhenRootConditionDoesNotExist() {
      ConditionCreateInput rootInput = new ConditionCreateInput();
      rootInput.setTemporaryId("tmp-root");
      rootInput.setType(ConditionType.AND);

      EventInput input =
          EventInput.builder().name("x").workflowId("wf").conditions(List.of(rootInput)).build();
      when(conditionRepository.findById("missing-root")).thenReturn(Optional.empty());

      assertThrows(
          EntityNotFoundException.class,
          () -> conditionService.updateConditionTree("missing-root", input));
    }
  }

  /* ============================================================
   * MappingTypeResolution
   * ============================================================ */
  @Nested
  class MappingTypeResolution {

    /** MAPPER condition with explicit LOCAL → stays LOCAL. */
    @Test
    void shouldPreserveMappingType_whenMapperConditionHasExplicitValue() {
      // -------- Prepare --------
      ConditionCreateInput mapperInput = new ConditionCreateInput();
      mapperInput.setTemporaryId("tmp-mapper");
      mapperInput.setType(ConditionType.MAPPER);
      mapperInput.setMappingType(MappingType.LOCAL);

      EventInput input =
          EventInput.builder()
              .name("ev-mr")
              .workflowId("wf-mr")
              .conditions(List.of(mapperInput))
              .build();

      when(conditionRepository.save(any(Condition.class))).thenAnswer(inv -> inv.getArgument(0));

      // -------- Act --------
      Condition root = conditionService.createConditionTree(input);

      // -------- Assert --------
      assertEquals(MappingType.LOCAL, root.getMappingType());
    }

    /** MAPPER condition with no mappingType → defaults to DEFAULT. */
    @Test
    void shouldDefaultMappingTypeToDefault_whenMapperConditionHasNullMappingType() {
      // -------- Prepare --------
      ConditionCreateInput mapperInput = new ConditionCreateInput();
      mapperInput.setTemporaryId("tmp-mapper");
      mapperInput.setType(ConditionType.MAPPER);
      mapperInput.setMappingType(null); // not provided — should be auto-defaulted

      EventInput input =
          EventInput.builder()
              .name("ev-def")
              .workflowId("wf-def")
              .conditions(List.of(mapperInput))
              .build();

      when(conditionRepository.save(any(Condition.class))).thenAnswer(inv -> inv.getArgument(0));

      // -------- Act --------
      Condition root = conditionService.createConditionTree(input);

      // -------- Assert --------
      assertEquals(
          MappingType.DEFAULT,
          root.getMappingType(),
          "mappingType should be auto-defaulted to DEFAULT for MAPPER conditions");
    }

    /** Non-MAPPER condition never carries a mappingType. */
    @Test
    void shouldLeaveMappingTypeNull_whenNonMapperCondition() {
      // -------- Prepare --------
      ConditionCreateInput eqInput = new ConditionCreateInput();
      eqInput.setTemporaryId("tmp-eq");
      eqInput.setType(ConditionType.EQ);
      eqInput.setValue("445");

      EventInput input =
          EventInput.builder()
              .name("ev-nm")
              .workflowId("wf-nm")
              .conditions(List.of(eqInput))
              .build();

      when(conditionRepository.save(any(Condition.class))).thenAnswer(inv -> inv.getArgument(0));

      // -------- Act --------
      Condition root = conditionService.createConditionTree(input);

      // -------- Assert --------
      assertNull(root.getMappingType(), "mappingType must be null for non-MAPPER conditions");
    }
  }

  /* ============================================================
   * isFilterConditionValid / evaluateLeafCondition
   * ============================================================ */
  @Nested
  class IsFilterConditionValid {

    private Condition leaf(ConditionType type, String value) {
      return leaf(type, value, true);
    }

    private Condition leaf(ConditionType type, String value, boolean caseSensitive) {
      Condition c = new Condition();
      c.setType(type);
      c.setValue(value);
      c.setCaseSensitive(caseSensitive);
      return c;
    }

    // -- null root filter --

    @Test
    void shouldReturnTrue_whenRootFilterIsNull() {
      // -------- Act / Assert --------
      assertTrue(conditionUtils.isFilterConditionValid("anything", null));
    }

    // -- AND logical operator --

    @Test
    void shouldReturnTrue_whenAndNode_withNoChildren() {
      // allMatch on an empty stream is vacuously true
      // -------- Prepare --------
      Condition and = new Condition();
      and.setType(ConditionType.AND);

      // -------- Act / Assert --------
      assertTrue(conditionUtils.isFilterConditionValid("x", and));
    }

    @Test
    void shouldReturnTrue_whenAndNode_allChildrenPass() {
      // -------- Prepare --------
      Condition and = new Condition();
      and.setType(ConditionType.AND);
      and.getConditionChildren().add(leaf(ConditionType.IS_NOT_NULL, null));
      and.getConditionChildren().add(leaf(ConditionType.EQ, "admin"));

      // -------- Act / Assert --------
      assertTrue(conditionUtils.isFilterConditionValid("admin", and));
    }

    @Test
    void shouldReturnFalse_whenAndNode_oneChildFails() {
      // -------- Prepare --------
      Condition and = new Condition();
      and.setType(ConditionType.AND);
      and.getConditionChildren().add(leaf(ConditionType.IS_NOT_NULL, null)); // passes
      and.getConditionChildren().add(leaf(ConditionType.EQ, "admin")); // fails for "other"

      // -------- Act / Assert --------
      assertFalse(conditionUtils.isFilterConditionValid("other", and));
    }

    // -- OR logical operator --

    @Test
    void shouldReturnFalse_whenOrNode_withNoChildren() {
      // anyMatch on an empty stream is false
      // -------- Prepare --------
      Condition or = new Condition();
      or.setType(ConditionType.OR);

      // -------- Act / Assert --------
      assertFalse(conditionUtils.isFilterConditionValid("x", or));
    }

    @Test
    void shouldReturnTrue_whenOrNode_atLeastOneChildPasses() {
      // -------- Prepare --------
      Condition or = new Condition();
      or.setType(ConditionType.OR);
      or.getConditionChildren().add(leaf(ConditionType.EQ, "admin")); // fails for "other"
      or.getConditionChildren().add(leaf(ConditionType.IS_NOT_NULL, null)); // passes for "other"

      // -------- Act / Assert --------
      assertTrue(conditionUtils.isFilterConditionValid("other", or));
    }

    @Test
    void shouldReturnFalse_whenOrNode_allChildrenFail() {
      // -------- Prepare --------
      Condition or = new Condition();
      or.setType(ConditionType.OR);
      or.getConditionChildren().add(leaf(ConditionType.EQ, "admin"));
      or.getConditionChildren().add(leaf(ConditionType.EQ, "root"));

      // -------- Act / Assert --------
      assertFalse(conditionUtils.isFilterConditionValid("other", or));
    }

    /* ----------------------------------------------------------
     * LeafConditions — exercises evaluateLeafCondition for every
     * ConditionType branch handled in the private switch.
     * ---------------------------------------------------------- */
    @Nested
    class LeafConditions {

      // -- IS_NULL --

      @Test
      void isNull_shouldReturnTrue_whenValueIsNull() {
        assertTrue(conditionUtils.isFilterConditionValid(null, leaf(ConditionType.IS_NULL, null)));
      }

      @Test
      void isNull_shouldReturnFalse_whenValueIsNotNull() {
        assertFalse(
            conditionUtils.isFilterConditionValid("val", leaf(ConditionType.IS_NULL, null)));
      }

      // -- IS_NOT_NULL --

      @Test
      void isNotNull_shouldReturnTrue_whenValueIsNotNull() {
        assertTrue(
            conditionUtils.isFilterConditionValid("val", leaf(ConditionType.IS_NOT_NULL, null)));
      }

      @Test
      void isNotNull_shouldReturnFalse_whenValueIsNull() {
        assertFalse(
            conditionUtils.isFilterConditionValid(null, leaf(ConditionType.IS_NOT_NULL, null)));
      }

      // -- EQ --

      @Test
      void eq_shouldReturnTrue_whenValuesMatch_caseInsensitive() {
        assertTrue(
            conditionUtils.isFilterConditionValid("Admin", leaf(ConditionType.EQ, "admin", false)));
      }

      @Test
      void eq_shouldReturnFalse_whenValuesDontMatch() {
        assertFalse(conditionUtils.isFilterConditionValid("root", leaf(ConditionType.EQ, "admin")));
      }

      @Test
      void eq_shouldReturnFalse_whenActualValueIsNull() {
        assertFalse(conditionUtils.isFilterConditionValid(null, leaf(ConditionType.EQ, "admin")));
      }

      // -- NEQ --

      @Test
      void neq_shouldReturnFalse_whenValuesMatch() {
        assertFalse(
            conditionUtils.isFilterConditionValid("admin", leaf(ConditionType.NEQ, "admin")));
      }

      @Test
      void neq_shouldReturnTrue_whenValuesDontMatch() {
        assertTrue(conditionUtils.isFilterConditionValid("root", leaf(ConditionType.NEQ, "admin")));
      }

      @Test
      void neq_shouldReturnFalse_whenActualValueIsNull() {
        assertFalse(conditionUtils.isFilterConditionValid(null, leaf(ConditionType.NEQ, "admin")));
      }

      // -- IN --

      @Test
      void in_shouldReturnTrue_whenValueIsInTargetList() {
        assertTrue(
            conditionUtils.isFilterConditionValid(
                "admin", leaf(ConditionType.IN, "admin, root, guest")));
      }

      @Test
      void in_shouldReturnFalse_whenValueIsNotInTargetList() {
        assertFalse(
            conditionUtils.isFilterConditionValid(
                "unknown", leaf(ConditionType.IN, "admin, root")));
      }

      @Test
      void in_shouldTrimSingleTargetCandidate() {
        assertTrue(
            conditionUtils.isFilterConditionValid(
                "prefix-admin-suffix", leaf(ConditionType.IN, "  admin  ")));
      }

      @Test
      void in_shouldBeCaseInsensitive() {
        assertTrue(
            conditionUtils.isFilterConditionValid(
                "ADMIN", leaf(ConditionType.IN, "admin, root", false)));
      }

      @Test
      void in_shouldReturnFalse_whenActualValueIsNull() {
        assertFalse(conditionUtils.isFilterConditionValid(null, leaf(ConditionType.IN, "admin")));
      }

      @Test
      void in_shouldReturnFalse_whenTargetIsNull() {
        assertFalse(conditionUtils.isFilterConditionValid("admin", leaf(ConditionType.IN, null)));
      }

      // -- NIN --

      @Test
      void nin_shouldReturnFalse_whenValueIsInTargetList() {
        assertFalse(
            conditionUtils.isFilterConditionValid("admin", leaf(ConditionType.NIN, "admin, root")));
      }

      @Test
      void nin_shouldReturnTrue_whenValueIsNotInTargetList() {
        assertTrue(
            conditionUtils.isFilterConditionValid(
                "unknown", leaf(ConditionType.NIN, "admin, root")));
      }

      @Test
      void nin_shouldReturnFalse_whenActualValueIsNull() {
        assertFalse(conditionUtils.isFilterConditionValid(null, leaf(ConditionType.NIN, "admin")));
      }

      // -- GT --

      @Test
      void gt_shouldReturnTrue_whenActualIsGreaterThanTarget() {
        assertTrue(conditionUtils.isFilterConditionValid("10", leaf(ConditionType.GT, "5")));
      }

      @Test
      void gt_shouldReturnFalse_whenActualIsEqualToTarget() {
        assertFalse(conditionUtils.isFilterConditionValid("5", leaf(ConditionType.GT, "5")));
      }

      @Test
      void gt_shouldReturnFalse_whenActualIsLessThanTarget() {
        assertFalse(conditionUtils.isFilterConditionValid("3", leaf(ConditionType.GT, "5")));
      }

      @Test
      void gt_shouldReturnFalse_whenActualValueIsNull() {
        assertFalse(conditionUtils.isFilterConditionValid(null, leaf(ConditionType.GT, "5")));
      }

      @Test
      void gt_shouldReturnFalse_whenActualValueIsNotNumeric() {
        assertFalse(conditionUtils.isFilterConditionValid("abc", leaf(ConditionType.GT, "5")));
      }

      // -- GTE --

      @Test
      void gte_shouldReturnTrue_whenActualIsGreaterThanTarget() {
        assertTrue(conditionUtils.isFilterConditionValid("10", leaf(ConditionType.GTE, "5")));
      }

      @Test
      void gte_shouldReturnTrue_whenActualIsEqualToTarget() {
        assertTrue(conditionUtils.isFilterConditionValid("5", leaf(ConditionType.GTE, "5")));
      }

      @Test
      void gte_shouldReturnFalse_whenActualIsLessThanTarget() {
        assertFalse(conditionUtils.isFilterConditionValid("3", leaf(ConditionType.GTE, "5")));
      }

      @Test
      void gte_shouldReturnFalse_whenActualValueIsNull() {
        assertFalse(conditionUtils.isFilterConditionValid(null, leaf(ConditionType.GTE, "5")));
      }

      // -- LT --

      @Test
      void lt_shouldReturnTrue_whenActualIsLessThanTarget() {
        assertTrue(conditionUtils.isFilterConditionValid("3", leaf(ConditionType.LT, "5")));
      }

      @Test
      void lt_shouldReturnFalse_whenActualIsEqualToTarget() {
        assertFalse(conditionUtils.isFilterConditionValid("5", leaf(ConditionType.LT, "5")));
      }

      @Test
      void lt_shouldReturnFalse_whenActualIsGreaterThanTarget() {
        assertFalse(conditionUtils.isFilterConditionValid("10", leaf(ConditionType.LT, "5")));
      }

      @Test
      void lt_shouldReturnFalse_whenActualValueIsNull() {
        assertFalse(conditionUtils.isFilterConditionValid(null, leaf(ConditionType.LT, "5")));
      }

      // -- LTE --

      @Test
      void lte_shouldReturnTrue_whenActualIsLessThanTarget() {
        assertTrue(conditionUtils.isFilterConditionValid("3", leaf(ConditionType.LTE, "5")));
      }

      @Test
      void lte_shouldReturnTrue_whenActualIsEqualToTarget() {
        assertTrue(conditionUtils.isFilterConditionValid("5", leaf(ConditionType.LTE, "5")));
      }

      @Test
      void lte_shouldReturnFalse_whenActualIsGreaterThanTarget() {
        assertFalse(conditionUtils.isFilterConditionValid("10", leaf(ConditionType.LTE, "5")));
      }

      @Test
      void lte_shouldReturnFalse_whenActualValueIsNull() {
        assertFalse(conditionUtils.isFilterConditionValid(null, leaf(ConditionType.LTE, "5")));
      }

      @Test
      void default_shouldReturnTrue_forUnrecognizedLeafType() {
        assertTrue(
            conditionUtils.isFilterConditionValid("any", leaf(ConditionType.DEPEND_ON, "some-id")));
      }
    }
  }

  /* ============================================================
   * isFilterTreeSatisfied — empty AND node defense
   * ============================================================ */
  @Nested
  class FilterTreeEmptyAndNode {

    @Test
    void given_andNodeWithNoChildren_should_returnFalse() throws Exception {
      // Arrange: AND node with empty children list
      Condition andNode =
          Condition.builder()
              .type(ConditionType.AND)
              .build(); // conditionChildren defaults to empty

      // Access private method via reflection
      java.lang.reflect.Method method =
          ConditionService.class.getDeclaredMethod(
              "isFilterTreeSatisfied",
              Condition.class,
              java.util.function.Supplier.class,
              java.util.function.Predicate.class);
      method.setAccessible(true);

      java.util.function.Supplier<?> dummySupplier = () -> null;

      java.util.function.Predicate<java.util.Set<String>> admitAll = marking -> true;

      // Act
      boolean result = (boolean) method.invoke(conditionService, andNode, dummySupplier, admitAll);

      // Assert — an empty AND must NOT be satisfied (gate must stay closed)
      assertFalse(result);
    }

    @Test
    void given_andNodeWithNullChildren_should_returnFalse() throws Exception {
      // Arrange: AND node with null children
      Condition andNode = Condition.builder().type(ConditionType.AND).build();
      andNode.setConditionChildren(null);

      java.lang.reflect.Method method =
          ConditionService.class.getDeclaredMethod(
              "isFilterTreeSatisfied",
              Condition.class,
              java.util.function.Supplier.class,
              java.util.function.Predicate.class);
      method.setAccessible(true);

      java.util.function.Supplier<?> dummySupplier = () -> null;

      java.util.function.Predicate<java.util.Set<String>> admitAll = marking -> true;

      // Act
      boolean result = (boolean) method.invoke(conditionService, andNode, dummySupplier, admitAll);

      // Assert
      assertFalse(result);
    }
  }

  /* ============================================================
   * findEventsByWorkflowId — cold read with complete tree
   * ============================================================ */
  @Nested
  class FindEventsByWorkflowId {

    @Test
    void given_deepEventTree_when_readByWorkflow_should_returnCompleteContent_withoutLazyInit() {
      // GIVEN a workflow with a root AND "totoCond" -> child OR group -> leaf EQ "toto"
      //       root.getConditionChildren() is left EMPTY to simulate the cold read
      String workflowId = "wf-1";

      Condition root = Condition.builder().type(ConditionType.AND).build();
      root.setId("root-id");
      root.setName("totoCond");
      root.setWorkflowId(workflowId);
      root.setConditionChildren(List.of()); // simulate uninitialized lazy collection

      Condition childGroup =
          Condition.builder().type(ConditionType.OR).conditionParent(root).build();
      childGroup.setId("child-group-id");
      childGroup.setWorkflowId(workflowId);
      childGroup.setConditionChildren(List.of()); // not initialized

      Condition leaf =
          Condition.builder()
              .type(ConditionType.EQ)
              .key("text")
              .value("toto")
              .conditionParent(childGroup)
              .build();
      leaf.setId("leaf-id");
      leaf.setWorkflowId(workflowId);

      // Repository returns the FLAT list (root + descendants)
      when(conditionRepository.findAllByWorkflowIdAndTypeNot(workflowId, ConditionType.MAPPER))
          .thenReturn(List.of(root, childGroup, leaf));

      // WHEN
      List<EventOutput> events = conditionService.findEventsByWorkflowId(workflowId);

      // THEN one event returned
      assertEquals(1, events.size());
      EventOutput event = events.get(0);
      assertEquals("totoCond", event.getName());

      // The event contains root + child group + leaf = 3 conditions
      assertEquals(3, event.getConditions().size());

      // The leaf value "toto" is present in the mapped output
      assertTrue(
          event.getConditions().stream().anyMatch(c -> "toto".equals(c.getValue())),
          "Leaf condition with value 'toto' should be in the event output");
    }

    @Test
    void given_twoIndependentEvents_when_readByWorkflow_should_notContaminateEachOther() {
      // GIVEN two independent root events in the same workflow
      String workflowId = "wf-2";

      Condition rootA = Condition.builder().type(ConditionType.AND).build();
      rootA.setId("root-a");
      rootA.setName("EventA");
      rootA.setWorkflowId(workflowId);
      rootA.setConditionChildren(List.of());

      Condition leafA =
          Condition.builder()
              .type(ConditionType.EQ)
              .key("field_a")
              .value("valueA")
              .conditionParent(rootA)
              .build();
      leafA.setId("leaf-a");
      leafA.setWorkflowId(workflowId);

      Condition rootB = Condition.builder().type(ConditionType.OR).build();
      rootB.setId("root-b");
      rootB.setName("EventB");
      rootB.setWorkflowId(workflowId);
      rootB.setConditionChildren(List.of());

      Condition leafB =
          Condition.builder()
              .type(ConditionType.EQ)
              .key("field_b")
              .value("valueB")
              .conditionParent(rootB)
              .build();
      leafB.setId("leaf-b");
      leafB.setWorkflowId(workflowId);

      when(conditionRepository.findAllByWorkflowIdAndTypeNot(workflowId, ConditionType.MAPPER))
          .thenReturn(List.of(rootA, leafA, rootB, leafB));

      // WHEN
      List<EventOutput> events = conditionService.findEventsByWorkflowId(workflowId);

      // THEN two events returned
      assertEquals(2, events.size());

      EventOutput eventA =
          events.stream().filter(e -> "EventA".equals(e.getName())).findFirst().orElseThrow();
      EventOutput eventB =
          events.stream().filter(e -> "EventB".equals(e.getName())).findFirst().orElseThrow();

      // EventA has root + leafA = 2 conditions, NOT leafB
      assertEquals(2, eventA.getConditions().size());
      assertTrue(eventA.getConditions().stream().anyMatch(c -> "valueA".equals(c.getValue())));
      assertFalse(
          eventA.getConditions().stream().anyMatch(c -> "valueB".equals(c.getValue())),
          "EventA must not contain EventB's leaf");

      // EventB has root + leafB = 2 conditions, NOT leafA
      assertEquals(2, eventB.getConditions().size());
      assertTrue(eventB.getConditions().stream().anyMatch(c -> "valueB".equals(c.getValue())));
      assertFalse(
          eventB.getConditions().stream().anyMatch(c -> "valueA".equals(c.getValue())),
          "EventB must not contain EventA's leaf");
    }
  }

  /* ============================================================
   * Logic-map freeze (ADR-005) — create / update / delete guards
   * ============================================================ */
  @Nested
  class LogicMapFreezeTests {

    private Workflow workflowWithSimulation(String workflowId, ExerciseStatus status) {
      Exercise simulation = new Exercise();
      simulation.setStatus(status);
      return Workflow.builder().id(workflowId).simulation(simulation).build();
    }

    private EventInput singleRootEventInput(String workflowId) {
      ConditionCreateInput rootInput = new ConditionCreateInput();
      rootInput.setTemporaryId("tmp-root");
      rootInput.setType(ConditionType.AND);
      return EventInput.builder()
          .name("event")
          .workflowId(workflowId)
          .conditions(List.of(rootInput))
          .build();
    }

    @Test
    void given_runningSimulation_should_rejectCreateConditionTree() {
      // Arrange
      String workflowId = "wf-running";
      when(workflowRepository.findById(workflowId))
          .thenReturn(Optional.of(workflowWithSimulation(workflowId, ExerciseStatus.RUNNING)));

      // Act & Assert
      assertThrows(
          WorkflowNotEditableException.class,
          () -> conditionService.createConditionTree(singleRootEventInput(workflowId)));
      verify(conditionRepository, never()).save(any());
    }

    @Test
    void given_scheduledSimulation_should_allowCreateConditionTree() {
      // Arrange
      String workflowId = "wf-scheduled";
      when(workflowRepository.findById(workflowId))
          .thenReturn(Optional.of(workflowWithSimulation(workflowId, ExerciseStatus.SCHEDULED)));
      when(conditionRepository.save(any(Condition.class))).thenAnswer(inv -> inv.getArgument(0));

      // Act & Assert
      assertDoesNotThrow(
          () -> conditionService.createConditionTree(singleRootEventInput(workflowId)));
    }

    @Test
    void given_persistedRootOnRunningSimulation_should_rejectUpdate_ignoringClientWorkflowId() {
      // Arrange — the persisted root belongs to a RUNNING simulation, while the client tries to
      // pass a SCHEDULED workflow id in the payload to bypass the freeze.
      String rootId = "root-1";
      String runningWorkflowId = "wf-running";
      Condition existingRoot = new Condition();
      existingRoot.setId(rootId);
      existingRoot.setWorkflowId(runningWorkflowId);
      existingRoot.setType(ConditionType.OR);
      when(conditionRepository.findById(rootId)).thenReturn(Optional.of(existingRoot));
      when(workflowRepository.findById(runningWorkflowId))
          .thenReturn(
              Optional.of(workflowWithSimulation(runningWorkflowId, ExerciseStatus.RUNNING)));

      EventInput input = singleRootEventInput("wf-scheduled-client-supplied");

      // Act & Assert
      assertThrows(
          WorkflowNotEditableException.class,
          () -> conditionService.updateConditionTree(rootId, input));
    }

    @Test
    void given_editableRoot_should_rejectUpdate_whenTargetWorkflowIsFrozen() {
      // Arrange — the persisted root is editable (SCHEDULED), but the client re-points it onto a
      // launched (RUNNING) workflow via the payload. Both source and target must be editable.
      String rootId = "root-1";
      String scheduledWorkflowId = "wf-scheduled-source";
      String frozenTargetWorkflowId = "wf-running-target";
      Condition existingRoot = new Condition();
      existingRoot.setId(rootId);
      existingRoot.setWorkflowId(scheduledWorkflowId);
      existingRoot.setType(ConditionType.OR);
      when(conditionRepository.findById(rootId)).thenReturn(Optional.of(existingRoot));
      when(workflowRepository.findById(scheduledWorkflowId))
          .thenReturn(
              Optional.of(workflowWithSimulation(scheduledWorkflowId, ExerciseStatus.SCHEDULED)));
      when(workflowRepository.findById(frozenTargetWorkflowId))
          .thenReturn(
              Optional.of(workflowWithSimulation(frozenTargetWorkflowId, ExerciseStatus.RUNNING)));

      EventInput input = singleRootEventInput(frozenTargetWorkflowId);

      // Act & Assert
      assertThrows(
          WorkflowNotEditableException.class,
          () -> conditionService.updateConditionTree(rootId, input));
    }

    @Test
    void given_runningSimulation_should_rejectDeleteConditionTree() {
      // Arrange
      String conditionRootId = "cond-1";
      String runningWorkflowId = "wf-running";
      Condition condition = new Condition();
      condition.setId(conditionRootId);
      condition.setWorkflowId(runningWorkflowId);
      when(conditionRepository.findById(conditionRootId)).thenReturn(Optional.of(condition));
      when(workflowRepository.findById(runningWorkflowId))
          .thenReturn(
              Optional.of(workflowWithSimulation(runningWorkflowId, ExerciseStatus.RUNNING)));

      // Act & Assert
      assertThrows(
          WorkflowNotEditableException.class,
          () -> conditionService.deleteConditionTree(conditionRootId));
      verify(conditionRepository, never()).deleteById(anyString());
    }

    @Test
    void given_unknownWorkflow_should_notBlockDelete() {
      // Arrange — no workflow found: the freeze guard is a no-op (scenario/unknown workflow).
      String conditionRootId = "cond-2";
      String workflowId = "wf-unknown";
      Condition condition = new Condition();
      condition.setId(conditionRootId);
      condition.setWorkflowId(workflowId);
      when(conditionRepository.findById(conditionRootId)).thenReturn(Optional.of(condition));
      when(workflowRepository.findById(workflowId)).thenReturn(Optional.empty());

      // Act & Assert
      assertDoesNotThrow(() -> conditionService.deleteConditionTree(conditionRootId));
      verify(conditionRepository).deleteById(conditionRootId);
    }
  }
}
