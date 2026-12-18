package io.openaev.processor.datapack;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.CredentialSecretReference;
import io.openaev.database.model.CredentialSecretReference.CREDENTIAL_AUTH_METHOD;
import io.openaev.database.model.CredentialSecretReference.CREDENTIAL_TYPE;
import io.openaev.database.model.Inject;
import io.openaev.database.model.SecretReference;
import io.openaev.database.model.Step;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.StepRepository;
import io.openaev.processor.MigrationProcessingResult;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.StepFixture;
import io.openaev.utils.fixtures.WorkflowFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.StepComposer;
import io.openaev.utils.fixtures.composers.WorkflowComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import lombok.SneakyThrows;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Deliberately NOT {@code @Transactional}: the datapack runs inside the tenant-scoped transaction
 * that {@code MigrationProcessor} opens, reproduced here by {@link #inScope}. Writes are committed
 * and cleaned up explicitly.
 */
@WithMockUser(isAdmin = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("DataPack V20261208 Migrate inject legacy credentials Integration Tests")
class V20261208MigrateInjectLegacyCredentialsIntegrationTest extends IntegrationTest {

  private static final String AWS_CONTENT =
      """
      {"aws_access_key_id":"AKIA-ONE","aws_secret_access_key":"secret-one",
       "aws_session_token":"token-one","aws_region":"us-east-1",
       "aws_account_id":"123456789012","aws_endpoint_url":"http://localhost:4566"}""";
  private static final String AZURE_CONTENT =
      """
      {"azure_client_id":"client-one","azure_client_secret":"secret-one",
       "azure_tenant_id":"tenant-one","azure_subscription_id":"sub-one",
       "azure_provider":"https://portal.azure.com"}""";
  private static final String GCP_PROWLER_CONTENT =
      """
      {"gcp_service_account_json":"{\\"type\\":\\"service_account\\"}",
       "gcp_project_id":"project-one"}""";
  private static final String GCP_STRATUS_CONTENT =
      """
      {"credential_source":"manual",
       "gcp_service_account_key":"{\\"type\\":\\"service_account\\"}",
       "gcp_project_id":"project-one","expectations":[]}""";

  private static final String MIGRATED_CREDENTIALS_FILTER =
      "secret_reference_name LIKE 'Migrated % credential %' AND tenant_id = ?1";

  @Autowired private V20261208_Migrate_inject_legacy_credentials dataPack;
  @Autowired private InjectRepository injectRepository;
  @Autowired private EntityManager entityManager;
  @Autowired private TenantScopedTransaction tenantTx;

  private final ObjectMapper objectMapper = new ObjectMapper();
  @Autowired private StepRepository stepRepository;
  @Autowired private StepComposer stepComposer;
  @Autowired private WorkflowComposer workflowComposer;
  @Autowired private ExerciseComposer exerciseComposer;

  private final List<String> injectIds = new ArrayList<>();
  private final List<String> workflowIds = new ArrayList<>();
  private final List<String> simulationIds = new ArrayList<>();

  @BeforeEach
  void setUp() {
    clean();
  }

  @AfterEach
  void tearDown() {
    clean();
  }

  static Stream<Arguments> legacyContents() {
    return Stream.of(
        Arguments.of(
            AWS_CONTENT,
            CREDENTIAL_TYPE.CLOUD_AWS,
            CREDENTIAL_AUTH_METHOD.AWS_ACCESS_KEY,
            List.of("aws_access_key_id", "aws_secret_access_key", "aws_session_token"),
            List.of("aws_region", "aws_account_id", "aws_endpoint_url")),
        Arguments.of(
            AZURE_CONTENT,
            CREDENTIAL_TYPE.CLOUD_AZURE,
            CREDENTIAL_AUTH_METHOD.AZURE_SERVICE_PRINCIPAL,
            List.of("azure_client_id", "azure_client_secret", "azure_tenant_id"),
            List.of("azure_subscription_id", "azure_provider")),
        Arguments.of(
            GCP_PROWLER_CONTENT,
            CREDENTIAL_TYPE.CLOUD_GCP,
            CREDENTIAL_AUTH_METHOD.GCP_SERVICE_ACCOUNT,
            List.of("gcp_service_account_json"),
            List.of("gcp_project_id")),
        Arguments.of(
            GCP_STRATUS_CONTENT,
            CREDENTIAL_TYPE.CLOUD_GCP,
            CREDENTIAL_AUTH_METHOD.GCP_SERVICE_ACCOUNT,
            List.of("gcp_service_account_key"),
            List.of("gcp_project_id", "expectations")));
  }

  @Nested
  @DisplayName("Migration of a legacy content")
  class LegacyContentMigration {

    @ParameterizedTest(name = "{1}")
    @MethodSource(
        "io.openaev.processor.datapack.V20261208MigrateInjectLegacyCredentialsIntegrationTest#legacyContents")
    @DisplayName("Should select a migrated credential and strip the secrets from the content")
    void given_legacyContent_should_selectMigratedCredentialAndStripSecrets(
        String content,
        CREDENTIAL_TYPE type,
        CREDENTIAL_AUTH_METHOD method,
        List<String> removedKeys,
        List<String> keptKeys) {
      // Arrange
      String injectId = persistInject(content);

      // Act
      MigrationProcessingResult result = processForDefaultTenant();

      // Assert
      assertThat(result).isEqualTo(MigrationProcessingResult.PROCESSED);
      inScope(
          () -> {
            Inject inject = findInject(injectId);
            assertThat(inject.getSecretReferences()).hasSize(1);
            CredentialSecretReference credential =
                (CredentialSecretReference) inject.getSecretReferences().get(0);
            assertThat(credential.getCredentialType()).isEqualTo(type);
            assertThat(credential.getCredentialAuthMethod()).isEqualTo(method);
            assertThat(credential.getLocation()).isNotBlank();
            assertThat(credential.getTags()).extracting("name").containsExactly("migrated");
            removedKeys.forEach(key -> assertThat(inject.getContent().has(key)).isFalse());
            keptKeys.forEach(key -> assertThat(inject.getContent().has(key)).isTrue());
            return null;
          });
    }

    @Test
    @DisplayName("Should switch a manual credential source to the credential manager")
    void given_manualCredentialSource_should_switchToCredentialManager() {
      // Arrange
      String injectId = persistInject(GCP_STRATUS_CONTENT);

      // Act
      processForDefaultTenant();

      // Assert
      inScope(
          () -> {
            assertThat(findInject(injectId).getContent().get("credential_source").asText())
                .isEqualTo("credential_manager");
            return null;
          });
    }

    @Test
    @DisplayName("Should share one credential between injects holding the same secret")
    void given_sameSecretInTwoInjects_should_shareOneCredential() {
      // Arrange
      String first = persistInject(AWS_CONTENT);
      String second = persistInject(AWS_CONTENT);
      String other = persistInject(AWS_CONTENT.replace("secret-one", "secret-two"));

      // Act
      processForDefaultTenant();

      // Assert
      inScope(
          () -> {
            String firstCredential = findInject(first).getSecretReferences().get(0).getId();
            String secondCredential = findInject(second).getSecretReferences().get(0).getId();
            String otherCredential = findInject(other).getSecretReferences().get(0).getId();
            assertThat(firstCredential).isEqualTo(secondCredential).isNotEqualTo(otherCredential);
            return null;
          });
    }

    @Test
    @DisplayName("Should leave an inject whose secret lacks its mandatory key id untouched")
    void given_secretWithoutKeyId_should_leaveInjectUntouched() {
      // Arrange
      String injectId = persistInject("{\"aws_secret_access_key\":\"secret-one\"}");

      // Act
      processForDefaultTenant();

      // Assert
      inScope(
          () -> {
            Inject inject = findInject(injectId);
            assertThat(inject.getSecretReferences()).isEmpty();
            assertThat(inject.getContent().has("aws_secret_access_key")).isTrue();
            return null;
          });
    }
  }

  @Nested
  @DisplayName("Content that must not lose its secret")
  class ContentKeptAsIs {

    @Test
    @DisplayName("Should select the credential manager when the content names no credential source")
    void given_noCredentialSource_should_setCredentialManager() {
      // Arrange
      String injectId = persistInject(AWS_CONTENT);

      // Act
      processForDefaultTenant();

      // Assert
      inScope(
          () -> {
            assertThat(findInject(injectId).getContent().get("credential_source").asText())
                .isEqualTo("credential_manager");
            return null;
          });
    }

    @Test
    @DisplayName("Should keep the secret of an inject whose AWS region no credential can hold")
    void given_unsupportedAwsRegion_should_leaveInjectUntouched() {
      // Arrange
      String injectId = persistInject(AWS_CONTENT.replace("us-east-1", "cn-north-1"));

      // Act
      processForDefaultTenant();

      // Assert
      inScope(
          () -> {
            Inject inject = findInject(injectId);
            assertThat(inject.getSecretReferences()).isEmpty();
            assertThat(inject.getContent().get("aws_region").asText()).isEqualTo("cn-north-1");
            assertThat(inject.getContent().has("aws_secret_access_key")).isTrue();
            return null;
          });
    }
  }

  @Nested
  @DisplayName("Large volumes and chaining templates")
  class VolumesAndTemplates {

    @Test
    @DisplayName("Should migrate every inject when they exceed one batch")
    void given_moreInjectsThanABatch_should_migrateAll() {
      // Arrange
      List<String> ids = new ArrayList<>();
      for (int i = 0; i < 105; i++) {
        ids.add(persistInject(AWS_CONTENT));
      }

      // Act
      processForDefaultTenant();

      // Assert
      inScope(
          () -> {
            assertThat(ids)
                .allSatisfy(
                    id -> {
                      Inject inject = findInject(id);
                      assertThat(inject.getSecretReferences()).hasSize(1);
                      assertThat(inject.getContent().has("aws_secret_access_key")).isFalse();
                    });
            return null;
          });
    }

    @Test
    @DisplayName("Should migrate the secret of a chaining step template and share the credential")
    void given_stepTemplateWithLegacySecret_should_selectSharedCredential() throws Exception {
      // Arrange
      String injectId = persistInject(AWS_CONTENT);
      String data =
          objectMapper
              .createObjectNode()
              .set("inject_content", objectMapper.readTree(AWS_CONTENT))
              .toString();
      Step template = StepFixture.getDefaultStepTemplate();
      template.setData(data);
      StepComposer.Composer step = stepComposer.forStep(template);
      WorkflowComposer.Composer workflow =
          workflowComposer
              .forWorkflow(WorkflowFixture.getDefaultWorkflowTemplate())
              .withSimulation(exerciseComposer.forExercise(ExerciseFixture.createDefaultExercise()))
              .withStep(step);
      inScope(() -> workflow.persist());
      String stepId = step.get().getId();
      workflowIds.add(workflow.get().getId());
      simulationIds.add(workflow.get().getSimulation().getId());

      // Act
      processForDefaultTenant();

      // Assert
      inScope(
          () -> {
            String injectCredential = findInject(injectId).getSecretReferences().get(0).getId();
            JsonNode migrated = readJson(stepRepository.findById(stepId).orElseThrow().getData());
            assertThat(migrated.get("inject_secret_references")).hasSize(1);
            assertThat(migrated.get("inject_secret_references").get(0).asText())
                .isEqualTo(injectCredential);
            assertThat(migrated.get("inject_content").has("aws_secret_access_key")).isFalse();
            assertThat(migrated.get("inject_content").get("credential_source").asText())
                .isEqualTo("credential_manager");
            return null;
          });
    }
  }

  @Nested
  @DisplayName("DataPack idempotence")
  class DataPackIdempotence {

    @Test
    @DisplayName("Should skip a second execution for the same tenant")
    void given_datapackAlreadyProcessed_should_skipSecondExecution() {
      // Arrange
      String injectId = persistInject(AWS_CONTENT);
      processForDefaultTenant();
      String credentialId =
          inScope(() -> findInject(injectId).getSecretReferences().get(0).getId());

      // Act
      MigrationProcessingResult result = processForDefaultTenant();

      // Assert
      assertThat(result).isEqualTo(MigrationProcessingResult.SKIPPED);
      assertThat(inScope(() -> findInject(injectId).getSecretReferences()))
          .extracting(SecretReference::getId)
          .containsExactly(credentialId);
    }
  }

  private <T> T inScope(Supplier<T> work) {
    return tenantTx.execute(TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), work);
  }

  private MigrationProcessingResult processForDefaultTenant() {
    return inScope(() -> dataPack.process(new Tenant(Tenant.DEFAULT_TENANT_UUID)));
  }

  @SneakyThrows
  private JsonNode readJson(String json) {
    return objectMapper.readTree(json);
  }

  @SneakyThrows
  private String persistInject(String content) {
    Inject inject = InjectFixture.getInjectWithoutContract();
    inject.setContent((ObjectNode) objectMapper.readTree(content));
    String id =
        inScope(
            () -> {
              Inject saved = injectRepository.save(inject);
              entityManager.flush();
              entityManager.clear();
              return saved.getId();
            });
    injectIds.add(id);
    return id;
  }

  private Inject findInject(String injectId) {
    return injectRepository.findByIdAndTenantId(injectId, Tenant.DEFAULT_TENANT_UUID).orElseThrow();
  }

  private void executeNative(String sql, Object... parameters) {
    var query = entityManager.createNativeQuery(sql);
    for (int i = 0; i < parameters.length; i++) {
      query.setParameter(i + 1, parameters[i]);
    }
    query.executeUpdate();
  }

  /** Removes what the datapack and the tests wrote, in dependency order. */
  private void clean() {
    inScope(
        () -> {
          String tenantId = Tenant.DEFAULT_TENANT_UUID;
          String migratedCredentialIds =
              "(SELECT secret_reference_id FROM secret_references WHERE "
                  + MIGRATED_CREDENTIALS_FILTER
                  + ")";
          List<?> secretIds =
              entityManager
                  .createNativeQuery(
                      "SELECT secret_reference_location FROM secret_references WHERE "
                          + MIGRATED_CREDENTIALS_FILTER)
                  .setParameter(1, tenantId)
                  .getResultList();
          injectIds.forEach(
              injectId -> {
                executeNative(
                    "DELETE FROM injects_secret_references WHERE inject_id = ?1", injectId);
                executeNative("DELETE FROM injects WHERE inject_id = ?1", injectId);
              });
          injectIds.clear();
          workflowIds.forEach(
              id -> {
                executeNative("DELETE FROM steps WHERE step_workflow_id = ?1", id);
                executeNative("DELETE FROM workflows WHERE workflow_id = ?1", id);
              });
          workflowIds.clear();
          simulationIds.forEach(
              id -> executeNative("DELETE FROM exercises WHERE exercise_id = ?1", id));
          simulationIds.clear();
          executeNative(
              "DELETE FROM injects_secret_references WHERE secret_reference_id IN "
                  + migratedCredentialIds,
              tenantId);
          executeNative(
              "DELETE FROM secret_reference_tags WHERE secret_reference_id IN "
                  + migratedCredentialIds,
              tenantId);
          executeNative(
              "DELETE FROM secret_references WHERE " + MIGRATED_CREDENTIALS_FILTER, tenantId);
          secretIds.forEach(
              secretId -> executeNative("DELETE FROM secrets WHERE secret_id = ?1", secretId));
          executeNative(
              "DELETE FROM tags WHERE tag_name = 'migrated' AND tenant_id = ?1", tenantId);
          executeNative(
              "DELETE FROM datapacks WHERE datapack_id = ?1 AND tenant_id = ?2",
              dataPack.getPackId(),
              tenantId);
          entityManager.flush();
          entityManager.clear();
          return null;
        });
  }
}
