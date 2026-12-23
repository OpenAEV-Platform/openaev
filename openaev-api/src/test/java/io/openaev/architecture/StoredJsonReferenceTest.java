package io.openaev.architecture;

import static io.openaev.architecture.JsonTypeDirtyOnLoadCatalog.jsonFieldValues;
import static io.openaev.architecture.JsonTypeDirtyOnLoadCatalog.jsonFields;
import static io.openaev.architecture.JsonTypeDirtyOnLoadCatalog.jsonFieldsByTable;
import static io.openaev.architecture.JsonTypeDirtyOnLoadCatalog.mappedEntities;
import static io.openaev.architecture.JsonTypeDirtyOnLoadCatalog.tableOf;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.architecture.JsonTypeDirtyOnLoadCatalog.JsonField;
import io.openaev.database.converter.ContentConverter;
import io.openaev.database.model.AiAttack;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetGroup;
import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE;
import io.openaev.database.model.CatalogConnector;
import io.openaev.database.model.CatalogConnectorConfiguration;
import io.openaev.database.model.Collector;
import io.openaev.database.model.Command;
import io.openaev.database.model.Condition;
import io.openaev.database.model.ConditionType;
import io.openaev.database.model.ConnectorInstanceConfiguration;
import io.openaev.database.model.ConnectorInstancePersisted;
import io.openaev.database.model.DetectionInjectExpectation;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.ExecutionTraceAction;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectDependency;
import io.openaev.database.model.InjectDependencyConditions;
import io.openaev.database.model.InjectDependencyId;
import io.openaev.database.model.InjectExpectationResult;
import io.openaev.database.model.InjectExpectationTrace;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Notification;
import io.openaev.database.model.NotificationTrigger;
import io.openaev.database.model.NotificationTriggerEventType;
import io.openaev.database.model.NotificationTriggerType;
import io.openaev.database.model.Notifier;
import io.openaev.database.model.NotifierType;
import io.openaev.database.model.Payload;
import io.openaev.database.model.PayloadArgument;
import io.openaev.database.model.PayloadCommandBlock;
import io.openaev.database.model.PayloadPrerequisite;
import io.openaev.database.model.PrimitiveType;
import io.openaev.database.model.Reporting;
import io.openaev.database.model.ReportingBranding;
import io.openaev.database.model.ReportingContextType;
import io.openaev.database.model.ReportingModule;
import io.openaev.database.model.ReportingModuleType;
import io.openaev.database.model.ReportingSchedule;
import io.openaev.database.model.ReportingSchedulePeriod;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.ScopeRuleSelectedMode;
import io.openaev.database.model.ScopeRuleSnapshot;
import io.openaev.database.model.ScopeRuleSnapshot.AssetSnapshot;
import io.openaev.database.model.ScopeRuleSnapshot.SecurityPlatformSnapshot;
import io.openaev.database.model.ScopeRuleSource;
import io.openaev.database.model.ScopeRuleValueType;
import io.openaev.database.model.SecurityCoverage;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.SecurityPlatform.SECURITY_PLATFORM_TYPE;
import io.openaev.database.model.StatusPayload;
import io.openaev.database.model.StatusPayloadDocument;
import io.openaev.database.model.Step;
import io.openaev.database.model.StixRefToExternalRef;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.model.UserEvent;
import io.openaev.database.model.UserEventType;
import io.openaev.database.model.Widget;
import io.openaev.database.model.WidgetLayout;
import io.openaev.database.model.Workflow;
import io.openaev.database.model.WorkflowScopeRule;
import io.openaev.database.model.WorkflowState;
import io.openaev.database.model.WorkflowStateEntry;
import io.openaev.database.model.WorkflowStatus;
import io.openaev.database.model.attackpath.AttackPathExecution;
import io.openaev.database.model.attackpath.AttackPathExecutionCollector;
import io.openaev.database.model.attackpath.AttackPathFinding;
import io.openaev.database.model.autonomous.AutonomousEvent;
import io.openaev.database.model.autonomous.AutonomousEventType;
import io.openaev.database.model.autonomous.AutonomousRun;
import io.openaev.database.model.autonomous.AutonomousRunStatus;
import io.openaev.database.model.autonomous.AutonomousScopeTarget;
import io.openaev.database.model.scenario.ScenarioRevision;
import io.openaev.engine.api.DateHistogramWidget;
import io.openaev.engine.api.HistogramInterval;
import io.openaev.engine.api.WidgetType;
import io.openaev.utils.CustomDashboardTimeRange;
import io.openaev.utils.fixtures.CatalogConnectorFixture;
import io.openaev.utils.fixtures.ConnectorInstanceFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.SecurityPlatformFixture;
import io.openaev.utils.fixtures.StepFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Query;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.persister.entity.AbstractEntityPersister;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** Pins the text of every JSON column, and that this text still loads into the same values. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Stored JSON columns keep their reference text")
class StoredJsonReferenceTest extends IntegrationTest {

  private static final String FOLDER = "db/";

  /** The fields written with Jackson through {@code ContentConverter} rather than a JSON type. */
  private static final Map<Class<?>, Field> CONVERTED_FIELDS = convertedFields();

  private static final Instant FIXED_INSTANT = Instant.parse("2026-01-02T03:04:05.123456789Z");
  private static final String FIXED_ID_1 = "0f6d3c52-8a8b-4c43-9d0e-0a9f2a4c8b01";
  private static final String FIXED_ID_2 = "4b1f2d7e-3c5a-4e6f-8b9c-1d2e3f4a5b02";

  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectorFixture injectorFixture;

  /** One row to store: the entity type it is built as, and how to build it. */
  record Case(String name, Class<?> type, Supplier<Object> build) {
    @Override
    public String toString() {
      return name;
    }
  }

  Stream<Case> allCases() {
    return Stream.of(
        new Case("payload", Command.class, this::command),
        new Case("ai attack payload", AiAttack.class, this::aiAttack),
        new Case("asset", Asset.class, this::asset),
        new Case("asset group", AssetGroup.class, this::assetGroup),
        new Case("collector", Collector.class, this::collector),
        new Case("notifier", Notifier.class, this::notifier),
        new Case("notification", Notification.class, this::notification),
        new Case("notification trigger", NotificationTrigger.class, this::notificationTrigger),
        new Case("reporting", Reporting.class, this::reporting),
        new Case("reporting schedule", ReportingSchedule.class, this::reportingSchedule),
        new Case("security coverage", SecurityCoverage.class, this::securityCoverage),
        new Case("widget", Widget.class, this::widget),
        new Case(
            "attack path execution collector",
            AttackPathExecutionCollector.class,
            this::attackPathExecutionCollector),
        new Case("attack path execution", AttackPathExecution.class, this::attackPathExecution),
        new Case("attack path finding", AttackPathFinding.class, this::attackPathFinding),
        new Case("workflow state entry", WorkflowStateEntry.class, this::workflowStateEntry),
        new Case("autonomous run", AutonomousRun.class, this::autonomousRun),
        new Case("autonomous event", AutonomousEvent.class, this::autonomousEvent),
        new Case("step", Step.class, this::step),
        new Case("condition", Condition.class, this::condition),
        new Case("workflow scope rule", WorkflowScopeRule.class, this::workflowScopeRule),
        new Case("scenario", Scenario.class, this::scenario),
        new Case("scenario revision", ScenarioRevision.class, this::scenarioRevision),
        new Case("inject status", InjectStatus.class, this::injectStatus),
        new Case("inject expectation", DetectionInjectExpectation.class, this::injectExpectation),
        new Case(
            "inject expectation result",
            InjectExpectationResult.class,
            this::injectExpectationResult),
        new Case(
            "inject expectation trace", InjectExpectationTrace.class, this::injectExpectationTrace),
        new Case(
            "catalog connector configuration",
            CatalogConnectorConfiguration.class,
            this::catalogConnectorConfiguration),
        new Case(
            "connector instance configuration",
            ConnectorInstanceConfiguration.class,
            this::connectorInstanceConfiguration),
        new Case("inject dependency", InjectDependency.class, this::injectDependency),
        new Case("user event", UserEvent.class, this::userEvent),
        new Case("inject", Inject.class, this::inject),
        new Case("execution trace", ExecutionTrace.class, this::executionTrace),
        new Case("injector contract", InjectorContract.class, this::injectorContract));
  }

  @Nested
  @DisplayName("Coverage")
  class Coverage {

    @Test
    @Tag("rfc_oaev_0002_tst_002")
    @DisplayName("given the entity model, every JSON column has a case")
    void given_the_entity_model_should_have_a_case_per_json_column() {
      // Arrange
      Set<String> expected =
          jsonFieldsByTable().entrySet().stream()
              .flatMap(
                  entry -> entry.getValue().stream().map(table -> columnKey(table, entry.getKey())))
              .collect(Collectors.toCollection(TreeSet::new));
      CONVERTED_FIELDS.forEach((entity, field) -> expected.add(columnKey(tableOf(entity), field)));

      // Act
      Set<String> covered =
          allCases()
              .flatMap(
                  aCase ->
                      storedColumns(aCase.type()).stream()
                          .map(column -> column.table() + "." + column.column()))
              .collect(Collectors.toCollection(TreeSet::new));

      // Assert
      assertEquals(expected, covered, "every JSON column needs a case in this class");
    }
  }

  @Nested
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  @DisplayName("Write")
  class Write {

    // The contract's converted column is written from its String field, not by the converter:
    // a Write case would only compare the test's own text
    Stream<Case> cases() {
      return allCases().filter(aCase -> aCase.type() != InjectorContract.class);
    }

    @ParameterizedTest(name = "{0}")
    @Tag("rfc_oaev_0002_tst_002")
    @MethodSource("cases")
    @DisplayName("given an entity, when saved, then each JSON column holds the reference text")
    void given_an_entity_should_store_the_reference_text(Case aCase) {
      // Arrange
      Object entity = aCase.build().get();

      // Act
      Object id = persist(entity);

      // Assert
      for (StoredColumn column : storedColumns(aCase.type())) {
        String stored = readColumn(entity, id, column);
        assertNotNull(stored, column.fileName() + " must carry data for the case to pin anything");
        JsonReferenceFiles.assertSameText(referencePath(column), stored);
      }
    }
  }

  @Nested
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  @DisplayName("Read")
  class Read {

    Stream<Case> cases() {
      return allCases();
    }

    @ParameterizedTest(name = "{0}")
    @Tag("rfc_oaev_0002_tst_003")
    @MethodSource("cases")
    @DisplayName("given the reference text in a JSON column, when loaded, then the values match")
    void given_the_reference_text_should_load_the_same_values(Case aCase) {
      // Arrange
      Object entity = aCase.build().get();
      Map<String, Object> expected = storedValues(entity, aCase.type());
      Object id = persist(entity);
      for (StoredColumn column : storedColumns(aCase.type())) {
        writeColumn(entity, id, column, JsonReferenceFiles.read(referencePath(column)));
      }
      entityManager.clear();

      // Act
      Object loaded = entityManager.find(entity.getClass(), id);

      // Assert
      assertNotNull(loaded);
      assertNotSame(entity, loaded, "the session must load the row, not return the saved entity");
      Map<String, Object> actual = storedValues(loaded, aCase.type());
      // A String-typed field holds JSON text that jsonb reformats: compare it as JSON, which still
      // fails on JSON stored as an encoded string.
      for (String key : List.copyOf(expected.keySet())) {
        if (expected.get(key) instanceof String json) {
          assertThatJson(actual.remove(key)).as(key).isEqualTo(json);
          expected.remove(key);
        }
      }
      assertThat(actual).usingRecursiveComparison().isEqualTo(expected);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_003")
    @DisplayName(
        "given text that is not JSON in a converted column, when loaded, then the field is null")
    void given_unreadable_converted_content_should_load_null() {
      // Arrange
      Object inject = inject();
      Object id = persist(inject);
      writeColumn(inject, id, storedColumns(Inject.class).getLast(), "not json {");
      entityManager.clear();

      // Act
      Inject loaded = entityManager.find(Inject.class, id);

      // Assert
      assertNotNull(loaded);
      assertNull(loaded.getContent());
    }
  }

  // -- storage access --

  /** A JSON column of an entity: the field it maps and the table and column it is stored in. */
  record StoredColumn(Field field, String table, String column) {
    String fieldKey() {
      return field.getDeclaringClass().getSimpleName() + "." + field.getName();
    }

    String fileName() {
      return table + "." + column + ".json";
    }
  }

  private static String columnKey(String table, JsonField field) {
    try {
      Field raw = field.declaringClass().getDeclaredField(field.fieldName());
      return table + "." + raw.getAnnotation(Column.class).name();
    } catch (NoSuchFieldException e) {
      throw new IllegalStateException("cannot read " + field, e);
    }
  }

  private static String columnKey(String table, Field field) {
    return table + "." + field.getAnnotation(Column.class).name();
  }

  private static Map<Class<?>, Field> convertedFields() {
    Map<Class<?>, Field> fields = new HashMap<>();
    for (Class<?> entity : mappedEntities()) {
      for (Class<?> type = entity; type != Object.class; type = type.getSuperclass()) {
        for (Field field : type.getDeclaredFields()) {
          Convert convert = field.getAnnotation(Convert.class);
          if (convert != null && convert.converter() == ContentConverter.class) {
            assertNull(
                fields.put(entity, field),
                entity.getSimpleName() + " has a second converted field: the test handles one");
          }
        }
      }
    }
    return fields;
  }

  private static List<StoredColumn> storedColumns(Class<?> type) {
    String table = tableOf(type);
    List<StoredColumn> columns = new ArrayList<>();
    for (JsonField field : jsonFields(type)) {
      columns.add(column(field.declaringClass(), field.fieldName(), table));
    }
    if (CONVERTED_FIELDS.containsKey(type)) {
      Field converted = CONVERTED_FIELDS.get(type);
      columns.add(column(converted.getDeclaringClass(), converted.getName(), table));
    }
    return columns;
  }

  private static StoredColumn column(Class<?> declaringClass, String fieldName, String table) {
    try {
      Field field = declaringClass.getDeclaredField(fieldName);
      field.setAccessible(true);
      return new StoredColumn(field, table, field.getAnnotation(Column.class).name());
    } catch (NoSuchFieldException e) {
      throw new IllegalStateException("cannot read " + declaringClass + "." + fieldName, e);
    }
  }

  private static Map<String, Object> storedValues(Object entity, Class<?> type) {
    Map<String, Object> values = new LinkedHashMap<>();
    jsonFieldValues(entity).forEach((field, value) -> values.put(field.key(), value));
    if (CONVERTED_FIELDS.containsKey(type)) {
      StoredColumn converted = storedColumns(type).getLast();
      try {
        values.put(converted.fieldKey(), converted.field().get(entity));
      } catch (IllegalAccessException e) {
        throw new IllegalStateException(e);
      }
    }
    return values;
  }

  private Object persist(Object entity) {
    entityManager.persist(entity);
    entityManager.flush();
    return entityManager.getEntityManagerFactory().getPersistenceUnitUtil().getIdentifier(entity);
  }

  // Native SQL reaches the raw column text past the JSON type; callers flush before a read and
  // clear the session after a write.
  private String readColumn(Object entity, Object id, StoredColumn column) {
    Map<String, Object> key = rowKey(entity, id);
    Query query =
        entityManager.createNativeQuery(
            "SELECT CAST("
                + column.column()
                + " AS text) FROM "
                + column.table()
                + " WHERE "
                + whereClause(key, 1));
    bind(query, 1, key);
    return (String) query.getSingleResult();
  }

  private void writeColumn(Object entity, Object id, StoredColumn column, String text) {
    Map<String, Object> key = rowKey(entity, id);
    Query query =
        entityManager.createNativeQuery(
            "UPDATE "
                + column.table()
                + " SET "
                + column.column()
                + " = CAST(?1 AS "
                + columnType(column)
                + ") WHERE "
                + whereClause(key, 2));
    query.setParameter(1, text);
    bind(query, 2, key);
    assertEquals(1, query.executeUpdate(), "the reference text must replace the stored one");
  }

  private String columnType(StoredColumn column) {
    return (String)
        entityManager
            .createNativeQuery(
                "SELECT data_type FROM information_schema.columns"
                    + " WHERE table_schema = current_schema() AND table_name = ?1"
                    + " AND column_name = ?2")
            .setParameter(1, column.table())
            .setParameter(2, column.column())
            .getSingleResult();
  }

  /**
   * The identifier columns of the entity's row with their values, composite identifiers included (a
   * collector is keyed by its id and tenant, an inject dependency by its two injects).
   */
  private Map<String, Object> rowKey(Object entity, Object id) {
    AbstractEntityPersister persister =
        (AbstractEntityPersister)
            entityManager
                .getEntityManagerFactory()
                .unwrap(SessionFactoryImplementor.class)
                .getMappingMetamodel()
                .getEntityDescriptor(entity.getClass());
    String[] columns = persister.getIdentifierColumnNames();
    List<Object> values = new ArrayList<>();
    persister
        .getIdentifierMapping()
        .breakDownJdbcValues(
            id,
            (index, value, mapping) -> values.add(value),
            entityManager.unwrap(SharedSessionContractImplementor.class));
    Map<String, Object> key = new LinkedHashMap<>();
    for (int i = 0; i < columns.length; i++) {
      key.put(columns[i], values.get(i));
    }
    return key;
  }

  private static String whereClause(Map<String, Object> key, int firstParameter) {
    List<String> predicates = new ArrayList<>();
    int index = firstParameter;
    for (String column : key.keySet()) {
      predicates.add(column + " = ?" + index++);
    }
    return String.join(" AND ", predicates);
  }

  private static void bind(Query query, int firstParameter, Map<String, Object> key) {
    int index = firstParameter;
    for (Object value : key.values()) {
      query.setParameter(index++, value);
    }
  }

  private static String referencePath(StoredColumn column) {
    return FOLDER + column.fileName();
  }

  // -- representative values --

  private Tenant defaultTenant() {
    return entityManager.getReference(Tenant.class, Tenant.DEFAULT_TENANT_UUID);
  }

  private User currentUser() {
    return entityManager.getReference(User.class, testUserHolder.get().getId());
  }

  /**
   * A map like a real stored configuration: values of several types, numbers of several kinds,
   * {@code null}, empty and nested collections.
   */
  private static Map<String, Object> trickyMap() {
    Map<String, Object> nested = new LinkedHashMap<>();
    nested.put("key", "value");
    nested.put("empty_map", new LinkedHashMap<>());
    Map<String, Object> value = new LinkedHashMap<>();
    value.put("label", "reference");
    value.put("int", 3);
    value.put("long", 3_000_000_000L);
    value.put("double", 1.5);
    value.put("small_double", 1.0E-7);
    value.put("negative", -42);
    value.put("enabled", true);
    value.put("nothing", null);
    value.put("tags", new ArrayList<>(List.of("one", "two")));
    value.put("empty_list", new ArrayList<>());
    value.put("nested", nested);
    return value;
  }

  private static ObjectNode trickyTree() {
    ObjectNode tree = JsonNodeFactory.instance.objectNode();
    tree.put("label", "reference");
    tree.put("int", 3);
    tree.put("long", 3_000_000_000L);
    tree.put("double", 1.5);
    tree.put("enabled", true);
    tree.putNull("nothing");
    tree.putArray("tags").add("one").add("two");
    tree.putArray("empty_list");
    tree.putObject("nested").put("key", "value").putObject("empty_map");
    return tree;
  }

  private static PayloadArgument payloadArgument() {
    PayloadArgument argument = new PayloadArgument();
    argument.setType(PrimitiveType.Text);
    argument.setKey("target");
    argument.setDefaultValue("localhost");
    argument.setSeparator(",");
    return argument;
  }

  private static PayloadPrerequisite payloadPrerequisite() {
    PayloadPrerequisite prerequisite = new PayloadPrerequisite();
    prerequisite.setExecutor("PowerShell");
    prerequisite.setGetCommand("install");
    prerequisite.setCheckCommand("check");
    prerequisite.setDescription(null);
    return prerequisite;
  }

  private void populatePayload(Payload payload) {
    payload.setTenant(defaultTenant());
    payload.setPlatforms(new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Windows});
    payload.setSource(Payload.PAYLOAD_SOURCE.MANUAL);
    payload.setStatus(Payload.PAYLOAD_STATUS.VERIFIED);
    Map<EXPECTATION_TYPE, List<SECURITY_PLATFORM_TYPE>> platforms = new LinkedHashMap<>();
    platforms.put(
        EXPECTATION_TYPE.PREVENTION,
        new ArrayList<>(List.of(SECURITY_PLATFORM_TYPE.EDR, SECURITY_PLATFORM_TYPE.XDR)));
    platforms.put(EXPECTATION_TYPE.DETECTION, new ArrayList<>());
    payload.setExpectedSecurityPlatforms(platforms);
    payload.setArguments(new ArrayList<>(List.of(payloadArgument())));
    payload.setPrerequisites(new ArrayList<>(List.of(payloadPrerequisite())));
  }

  private Object command() {
    Command payload = new Command(FIXED_ID_1, Command.COMMAND_TYPE, "reference");
    payload.setContent("echo reference");
    payload.setExecutor("PowerShell");
    populatePayload(payload);
    return payload;
  }

  private Object aiAttack() {
    AiAttack payload = new AiAttack(FIXED_ID_2, AiAttack.AI_ATTACK_TYPE, "reference");
    payload.setContent("reference prompt");
    populatePayload(payload);
    payload.setMultiTurn(trickyMap());
    payload.setSuccessDetector(trickyMap());
    return payload;
  }

  private Object asset() {
    Asset asset = new Asset();
    asset.setName("reference-asset");
    asset.setCreatedAt(FIXED_INSTANT);
    asset.setUpdatedAt(FIXED_INSTANT);
    asset.setTenant(defaultTenant());
    asset.setMetadata(trickyMap());
    asset.setAiTargetConfiguration(trickyMap());
    return asset;
  }

  private static Filters.FilterGroup filterGroup() {
    Filters.Filter filter = new Filters.Filter();
    filter.setKey("base_entity");
    filter.setMode(Filters.FilterMode.or);
    filter.setOperator(Filters.FilterOperator.eq);
    filter.setValues(new ArrayList<>(List.of("asset", "endpoint")));
    Filters.FilterGroup group = new Filters.FilterGroup();
    group.setMode(Filters.FilterMode.and);
    group.setFilters(new ArrayList<>(List.of(filter)));
    return group;
  }

  private Object assetGroup() {
    AssetGroup assetGroup = new AssetGroup();
    assetGroup.setName("reference-asset-group");
    assetGroup.setTenant(defaultTenant());
    assetGroup.setDynamicFilter(filterGroup());
    return assetGroup;
  }

  private Object collector() {
    Collector collector = new Collector();
    collector.setId(FIXED_ID_1);
    collector.setName("reference-collector");
    collector.setType("reference-collector");
    collector.setPeriod(60);
    collector.setTenantId(Tenant.DEFAULT_TENANT_UUID);
    collector.setState(trickyTree());
    return collector;
  }

  private Object notifier() {
    Notifier notifier = new Notifier();
    notifier.setName("reference-notifier");
    notifier.setType(NotifierType.WEBHOOK);
    notifier.setTenant(defaultTenant());
    notifier.setConfiguration(trickyMap());
    return notifier;
  }

  private Object notification() {
    Notification notification = new Notification();
    notification.setName("reference-notification");
    notification.setType(NotificationTriggerType.LIVE);
    notification.setUser(currentUser());
    notification.setTenant(defaultTenant());
    notification.setContent(new ArrayList<>(List.of(trickyMap(), new LinkedHashMap<>())));
    return notification;
  }

  private Object notificationTrigger() {
    NotificationTrigger trigger = new NotificationTrigger();
    trigger.setName("reference-trigger");
    trigger.setType(NotificationTriggerType.LIVE);
    trigger.setOwner(currentUser());
    trigger.setTenant(defaultTenant());
    trigger.setEventTypes(
        new ArrayList<>(
            List.of(NotificationTriggerEventType.CREATE, NotificationTriggerEventType.UPDATE)));
    trigger.setFilters(filterGroup());
    return trigger;
  }

  private Reporting buildReporting() {
    Reporting reporting = new Reporting();
    reporting.setName("reference-reporting");
    reporting.setContextType(ReportingContextType.PLATFORM);
    reporting.setTenant(defaultTenant());
    ReportingModule module = new ReportingModule();
    module.setModuleType(ReportingModuleType.CUSTOM_MARKDOWN);
    module.setModuleTitle("reference");
    module.setModuleConfig(trickyMap());
    reporting.setModules(new ArrayList<>(List.of(module)));
    ReportingBranding branding = new ReportingBranding();
    branding.setPrimaryColor("#001122");
    reporting.setBranding(branding);
    return reporting;
  }

  private Object reporting() {
    return buildReporting();
  }

  private Object reportingSchedule() {
    Reporting reporting = buildReporting();
    entityManager.persist(reporting);
    ReportingSchedule schedule = new ReportingSchedule();
    schedule.setReporting(reporting);
    schedule.setPeriod(ReportingSchedulePeriod.DAY);
    schedule.setOwner(currentUser());
    schedule.setTenant(defaultTenant());
    schedule.setRecipientEmails(new ArrayList<>(List.of("a@reference.test", "b@reference.test")));
    return schedule;
  }

  private static Set<StixRefToExternalRef> stixRefs(String stixRef) {
    return new HashSet<>(
        List.of(new StixRefToExternalRef(stixRef, new ArrayList<>(List.of("T1234", "T5678")))));
  }

  private Object securityCoverage() {
    SecurityCoverage coverage = new SecurityCoverage();
    coverage.setExternalId("reference-external-id");
    coverage.setExternalUrl("https://reference.test/coverage");
    coverage.setName("reference-coverage");
    coverage.setScheduling("P1D");
    coverage.setBundleHashMd5("0123456789abcdef0123456789abcdef");
    coverage.setContent("{\"type\":\"bundle\",\"objects\":[],\"spec_version\":2.1}");
    coverage.setTenant(defaultTenant());
    coverage.setAttackPatternRefs(stixRefs("attack-pattern--1"));
    coverage.setVulnerabilitiesRefs(stixRefs("vulnerability--1"));
    coverage.setIndicatorsRefs(stixRefs("indicator--1"));
    coverage.setArtifactsRefs(stixRefs("artifact--1"));
    return coverage;
  }

  private Object widget() {
    Widget widget = new Widget();
    widget.setType(WidgetType.VERTICAL_BAR_CHART);
    widget.setTenant(defaultTenant());
    DateHistogramWidget configuration = new DateHistogramWidget();
    configuration.setTitle("reference-widget");
    configuration.setDateAttribute("base_created_at");
    configuration.setTimeRange(CustomDashboardTimeRange.LAST_QUARTER);
    configuration.setInterval(HistogramInterval.day);
    configuration.setSeries(new ArrayList<>());
    widget.setWidgetConfiguration(configuration);
    widget.setLayout(new WidgetLayout());
    return widget;
  }

  private AttackPathExecution buildAttackPathExecution() {
    AttackPathExecution execution = new AttackPathExecution();
    execution.setTenant(defaultTenant());
    execution.setSimulationId(FIXED_ID_2);
    execution.setSourceKind("INJECT");
    execution.setTargetKind("ASSET");
    execution.setTargetKey("reference-target");
    execution.setExecutedAt(FIXED_INSTANT);
    return execution;
  }

  private Object attackPathExecution() {
    AttackPathExecution execution = buildAttackPathExecution();
    execution.setMarkingLevels(markingLevels());
    return execution;
  }

  private Object attackPathFinding() {
    AttackPathFinding finding = new AttackPathFinding();
    finding.setTenant(defaultTenant());
    finding.setSimulationId(FIXED_ID_2);
    finding.setType("IPv4");
    finding.setValue("10.0.0.1");
    finding.setEndpointKey("reference-endpoint");
    finding.setMarkingLevels(markingLevels());
    return finding;
  }

  private Object workflowStateEntry() {
    Workflow run = chainingRun();
    WorkflowState state = new WorkflowState();
    state.setTenant(run.getTenant());
    state.setWorkflowExecution(run);
    entityManager.persist(state);
    return WorkflowStateEntry.builder()
        .workflowState(state)
        .entryType(WorkflowStateEntry.EntryType.CORRELATED)
        .entryKey("reference-key")
        .entryValue("reference-value")
        .correlationHash("reference-hash")
        .correlationType("IPv4")
        .markingPaths(
            new ArrayList<>(
                List.of(
                    new ArrayList<>(List.of(FIXED_ID_1)),
                    new ArrayList<>(List.of(FIXED_ID_1, FIXED_ID_2)))))
        .build();
  }

  /** Two paths of marking levels, the shape the chaining writes: a reader needs one of them. */
  private static List<List<String>> markingLevels() {
    return new ArrayList<>(
        List.of(new ArrayList<>(List.of("TLP:4")), new ArrayList<>(List.of("PAP:2", "TLP:2"))));
  }

  private Object attackPathExecutionCollector() {
    AttackPathExecution execution = buildAttackPathExecution();
    entityManager.persist(execution);
    AttackPathExecutionCollector collector = new AttackPathExecutionCollector();
    collector.setId(FIXED_ID_2);
    collector.setTenant(defaultTenant());
    collector.setSimulationId(FIXED_ID_2);
    collector.setExecutionId(execution.getId());
    collector.setExpectationType("DETECTION");
    collector.setResultStatusLabel("SUCCESS");
    collector.setAlerts(trickyTree());
    return collector;
  }

  private AutonomousRun buildAutonomousRun() {
    AutonomousRun run = new AutonomousRun();
    run.setTenant(defaultTenant());
    run.setObjective("reference objective");
    run.setStatus(AutonomousRunStatus.CREATED);
    run.setScope(
        new ArrayList<>(
            List.of(
                new AutonomousScopeTarget("ASSETS", FIXED_ID_1),
                new AutonomousScopeTarget("TEAMS", FIXED_ID_2))));
    run.setAgentIds(new ArrayList<>(List.of("agent-a", "agent-b")));
    Map<String, String> modes = new LinkedHashMap<>();
    modes.put("agent-a", "SCOPED");
    modes.put("agent-b", "EXPANSIVE");
    run.setAgentModes(modes);
    run.setStepMirror(new LinkedHashMap<>(Map.of("step-sim", "step-scenario")));
    run.setEventMirror(new LinkedHashMap<>(Map.of("event-sim", "event-scenario")));
    return run;
  }

  private Object autonomousRun() {
    return buildAutonomousRun();
  }

  private Object autonomousEvent() {
    AutonomousRun run = buildAutonomousRun();
    entityManager.persist(run);
    AutonomousEvent event = new AutonomousEvent();
    event.setTenant(defaultTenant());
    event.setRunId(run.getId());
    event.setSequence(1L);
    event.setType(AutonomousEventType.DECISION);
    event.setTitle("reference-event");
    event.setData("{\"agent_name\":\"reference\",\"status\":\"start\",\"count\":2}");
    return event;
  }

  private Workflow chainingRun() {
    exerciseComposer.reset();
    Exercise exercise = ExerciseFixture.createDefaultExercise();
    exerciseComposer.forExercise(exercise).persist();
    Workflow run = WorkflowFixture.getDefaultWorkflowExecution(WorkflowStatus.RUN);
    run.setSimulation(exercise);
    entityManager.persist(run);
    return run;
  }

  private Object step() {
    Step step = StepFixture.getDefaultStepTemplate();
    step.setWorkflow(chainingRun());
    step.setData("{\"inject_title\":\"reference\",\"nested\":{\"b\":1,\"a\":2}}");
    step.setInput("{\"b\":[1,2],\"a\":\"x\"}");
    step.setOutput("{\"z\":true,\"y\":null}");
    step.setOutputParser("[{\"k\":\"v\"}]");
    step.setConditionKeyTypes(new ArrayList<>(List.of(PrimitiveType.Text, PrimitiveType.IPv4)));
    return step;
  }

  private Object condition() {
    Workflow run = chainingRun();
    Condition condition = new Condition();
    condition.setWorkflowId(run.getId());
    condition.setTenant(run.getTenant());
    condition.setType(ConditionType.EQ);
    condition.setKey("reference");
    condition.setValue("v");
    condition.setKeyTypes(new ArrayList<>(List.of(PrimitiveType.Text, PrimitiveType.Port)));
    condition.setCreationDate(FIXED_INSTANT);
    condition.setUpdateDate(FIXED_INSTANT);
    return condition;
  }

  private Object workflowScopeRule() {
    WorkflowScopeRule rule = new WorkflowScopeRule();
    rule.setWorkflow(chainingRun());
    rule.setSelectedMode(ScopeRuleSelectedMode.ALLOWLIST);
    rule.setRuleSource(ScopeRuleSource.ASSET_GROUP);
    rule.setRuleValue(FIXED_ID_1);
    rule.setValueType(ScopeRuleValueType.ASSET_GROUP_ID);
    rule.setSnapshotStart(
        ScopeRuleSnapshot.builder()
            .label("reference-group")
            .assets(
                new ArrayList<>(
                    List.of(
                        AssetSnapshot.builder()
                            .id(FIXED_ID_1)
                            .name("reference-asset")
                            .agentsCount(2)
                            .executors(new ArrayList<>(List.of("openaev-agent", "caldera")))
                            .markingIds(new ArrayList<>())
                            .build())))
            .build());
    rule.setSnapshotEnd(
        ScopeRuleSnapshot.builder()
            .label("reference-edr")
            .securityPlatform(
                SecurityPlatformSnapshot.builder()
                    .id(FIXED_ID_2)
                    .type(SECURITY_PLATFORM_TYPE.EDR.name())
                    .updatedAt(FIXED_INSTANT)
                    .build())
            .deleted(true)
            .build());
    return rule;
  }

  private Object scenario() {
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setTenant(defaultTenant());
    scenario.setAutonomousConfig(trickyMap());
    return scenario;
  }

  private Object scenarioRevision() {
    Scenario scenario = ScenarioFixture.getScenario();
    scenario.setTenant(defaultTenant());
    entityManager.persist(scenario);
    ScenarioRevision revision = new ScenarioRevision();
    revision.setTenant(defaultTenant());
    revision.setScenario(scenario);
    revision.setReason(ScenarioRevision.Reason.UPDATE);
    revision.setCatalogVersion("1.0.0");
    revision.setContent(trickyTree());
    return revision;
  }

  private Inject persistedInject() {
    injectComposer.reset();
    return injectComposer.forInject(InjectFixture.getDefaultInject()).persist().get();
  }

  private Object injectStatus() {
    StatusPayload payload = new StatusPayload();
    payload.setName("reference-payload");
    payload.setDescription(null);
    payload.setType(Command.COMMAND_TYPE);
    payload.setCleanupExecutor("PowerShell");
    payload.setPayloadCommandBlocks(
        new ArrayList<>(
            List.of(
                new PayloadCommandBlock(
                    "PowerShell", "echo one", new ArrayList<>(List.of("rm one", "rm two"))),
                new PayloadCommandBlock("bash", "echo two", new ArrayList<>()))));
    payload.setArguments(new ArrayList<>(List.of(payloadArgument())));
    payload.setPrerequisites(new ArrayList<>(List.of(payloadPrerequisite())));
    payload.setExternalId("reference-external-id");
    payload.setExecutableFile(new StatusPayloadDocument(FIXED_ID_1, "a.exe"));
    payload.setFileDropFile(new StatusPayloadDocument(FIXED_ID_2, "b.txt"));
    payload.setHostname("reference.test");
    payload.setIpSrc("10.0.0.1");
    payload.setIpDst("10.0.0.2");
    payload.setPortSrc(1234);
    payload.setPortDst(443);
    payload.setProtocol("TCP");
    InjectStatus status = new InjectStatus();
    status.setInject(persistedInject());
    status.setName(ExecutionStatus.EXECUTED);
    status.setTrackingSentDate(FIXED_INSTANT);
    status.setPayloadOutput(payload);
    return status;
  }

  private DetectionInjectExpectation buildInjectExpectation() {
    DetectionInjectExpectation expectation = new DetectionInjectExpectation();
    expectation.setInject(persistedInject());
    expectation.setExpectedScore(100.0);
    expectation.setExpirationTime(21600L);
    expectation.setExpectedSecurityPlatforms(
        new ArrayList<>(List.of(SECURITY_PLATFORM_TYPE.EDR, SECURITY_PLATFORM_TYPE.SIEM)));
    return expectation;
  }

  private Object injectExpectation() {
    return buildInjectExpectation();
  }

  private Object injectExpectationResult() {
    DetectionInjectExpectation expectation = buildInjectExpectation();
    entityManager.persist(expectation);
    Map<String, String> metadata = new LinkedHashMap<>();
    metadata.put("alert_id", "reference-alert");
    metadata.put("empty", "");
    return InjectExpectationResult.builder()
        .sourceId(FIXED_ID_1)
        .sourceType("collector")
        .sourceName("reference-collector")
        .result("Detected")
        .score(100.0)
        .date(FIXED_INSTANT)
        .metadata(metadata)
        .injectExpectation(expectation)
        .createdAt(FIXED_INSTANT)
        .updatedAt(FIXED_INSTANT)
        .build();
  }

  private Object injectExpectationTrace() {
    DetectionInjectExpectation expectation = buildInjectExpectation();
    entityManager.persist(expectation);
    SecurityPlatform platform = SecurityPlatformFixture.createDefault("reference-platform", "EDR");
    platform.setTenant(defaultTenant());
    entityManager.persist(platform);
    InjectExpectationTrace trace = new InjectExpectationTrace();
    trace.setInjectExpectation(expectation);
    trace.setSecurityPlatform(platform);
    trace.setAlertName("reference-alert");
    trace.setAlertLink("https://reference.invalid/alert");
    trace.setAlertDate(FIXED_INSTANT);
    trace.setMetadata(trickyMap());
    trace.setCreatedAt(FIXED_INSTANT);
    trace.setUpdatedAt(FIXED_INSTANT);
    return trace;
  }

  private CatalogConnector persistedCatalogConnector() {
    CatalogConnector connector =
        CatalogConnectorFixture.createCatalogConnectorWithClassName("reference-connector");
    entityManager.persist(connector);
    return connector;
  }

  private Object catalogConnectorConfiguration() {
    CatalogConnector connector = persistedCatalogConnector();
    CatalogConnectorConfiguration configuration = new CatalogConnectorConfiguration();
    configuration.setCatalogConnector(connector);
    configuration.setConnectorConfigurationKey("REFERENCE_KEY");
    configuration.setConnectorConfigurationType(
        CatalogConnectorConfiguration.CONNECTOR_CONFIGURATION_TYPE.OBJECT);
    configuration.setConnectorConfigurationDefault(trickyTree());
    return configuration;
  }

  private Object connectorInstanceConfiguration() {
    ConnectorInstancePersisted instance =
        ConnectorInstanceFixture.createDefaultConnectorInstance(Tenant.DEFAULT_TENANT_UUID);
    instance.setTenant(defaultTenant());
    instance.setCatalogConnector(persistedCatalogConnector());
    entityManager.persist(instance);
    ConnectorInstanceConfiguration configuration = new ConnectorInstanceConfiguration();
    configuration.setKey("REFERENCE_KEY");
    configuration.setConnectorInstance(instance);
    configuration.setValue(trickyTree());
    return configuration;
  }

  private Object injectDependency() {
    Inject parent = persistedInject();
    Inject child = persistedInject();
    InjectDependencyConditions.Condition condition = new InjectDependencyConditions.Condition();
    condition.setKey("Execution");
    condition.setValue(true);
    condition.setOperator(InjectDependencyConditions.DependencyOperator.eq);
    InjectDependencyConditions.InjectDependencyCondition dependencyCondition =
        new InjectDependencyConditions.InjectDependencyCondition();
    dependencyCondition.setMode(InjectDependencyConditions.DependencyMode.and);
    dependencyCondition.setConditions(new ArrayList<>(List.of(condition)));
    InjectDependencyId id = new InjectDependencyId();
    id.setInjectParent(parent);
    id.setInjectChildren(child);
    InjectDependency dependency = new InjectDependency();
    dependency.setCompositeId(id);
    dependency.setInjectDependencyCondition(dependencyCondition);
    dependency.setCreationDate(FIXED_INSTANT);
    dependency.setUpdateDate(FIXED_INSTANT);
    return dependency;
  }

  private Object userEvent() {
    UserEvent event = new UserEvent();
    event.setUser(currentUser());
    event.setType(UserEventType.LOGIN_SUCCESS);
    event.setPayload(trickyTree());
    event.setCreatedAt(FIXED_INSTANT);
    return event;
  }

  private Object inject() {
    Inject inject = InjectFixture.getDefaultInject();
    inject.setTenant(defaultTenant());
    inject.setContent(trickyTree());
    return inject;
  }

  private Object injectorContract() {
    InjectorContract contract = new InjectorContract();
    contract.setId(FIXED_ID_1);
    contract.setTenant(defaultTenant());
    contract.addInjector(injectorFixture.getWellKnownOaevImplantInjector());
    contract.setContent(trickyTree().toString());
    contract.setConvertedContent(trickyTree());
    return contract;
  }

  private Object executionTrace() {
    InjectStatus status = (InjectStatus) injectStatus();
    persist(status);
    ExecutionTrace trace =
        ExecutionTrace.getNewSuccessTrace("reference-trace", ExecutionTraceAction.EXECUTION);
    trace.setInjectStatus(status);
    trace.setTenant(defaultTenant());
    trace.setStructuredOutput(trickyTree());
    return trace;
  }
}
