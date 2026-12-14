package io.openaev.processor.datapack;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.api.credentials.form.CredentialInput;
import io.openaev.database.model.AzureEnvironments;
import io.openaev.database.model.CredentialSecretReference;
import io.openaev.database.model.CredentialSecretReference.CREDENTIAL_AUTH_METHOD;
import io.openaev.database.model.CredentialSecretReference.CREDENTIAL_TYPE;
import io.openaev.database.model.Inject;
import io.openaev.database.model.SecretReference;
import io.openaev.database.model.Step;
import io.openaev.database.model.Tenant;
import io.openaev.rest.tag.TagService;
import io.openaev.rest.tag.form.TagCreateInput;
import io.openaev.secrets.provider.SecretsProvider;
import io.openaev.secrets.provider.SecretsProviderResolver;
import io.openaev.service.DataPackService;
import io.openaev.service.chaining.StepService;
import io.openaev.service.credential.CredentialService;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Moves the plaintext cloud secrets that injects, and the chaining step templates that create
 * injects, kept in their content (AWS access key, Azure service principal, GCP service account)
 * into credentials selected on the inject, the way the credential selection of the inject form
 * does. An identical secret becomes one credential shared by its injects, tagged {@value
 * #MIGRATED_TAG_NAME}. A secret that cannot become a valid credential stays in its inject, which is
 * logged by id without any value.
 */
@Component
@Slf4j
public class V20261208_Migrate_inject_legacy_credentials extends DataPack {

  private static final String MIGRATED_TAG_NAME = "migrated";
  private static final String MIGRATED_TAG_COLOR = "#9e9e9e";
  private static final int BATCH_SIZE = 100;

  private static final String CREDENTIAL_SOURCE_KEY = "credential_source";
  private static final String CREDENTIAL_SOURCE_CREDENTIAL_MANAGER = "credential_manager";
  private static final String STEP_INJECT_CONTENT = "inject_content";
  private static final String STEP_SECRET_REFERENCES = "inject_secret_references";

  private static final String AWS_SECRET_ACCESS_KEY = "aws_secret_access_key";
  private static final String AZURE_CLIENT_SECRET = "azure_client_secret";
  private static final String GCP_SERVICE_ACCOUNT_JSON = "gcp_service_account_json";
  private static final String GCP_SERVICE_ACCOUNT_KEY = "gcp_service_account_key";

  private static final String DEFAULT_AWS_REGION = "us-east-1";
  private static final String DEFAULT_AZURE_ENVIRONMENT = "AzureCloud";

  // Native: a LIKE prefilter over the raw JSON text, which JPQL cannot express on the converted
  // content attribute. Read-only, so no listener side effect is lost. injects is a gated tenant
  // table: the inspector scopes it to the tenant of the datapack transaction. An empty value still
  // matches: the parsed content decides.
  private static final String LEGACY_INJECT_IDS_QUERY =
      "SELECT inject_id FROM injects WHERE inject_id > :afterId AND ("
          + "inject_content LIKE '%aws_secret_access_key%'"
          + " OR inject_content LIKE '%azure_client_secret%'"
          + " OR inject_content LIKE '%gcp_service_account_json%'"
          + " OR inject_content LIKE '%gcp_service_account_key%')"
          + " ORDER BY inject_id LIMIT :limit";

  private final EntityManager entityManager;
  private final SecretsProviderResolver secretsProviderResolver;
  private final TagService tagService;
  private final CredentialService credentialService;
  private final StepService stepService;
  private final ObjectMapper objectMapper;

  public V20261208_Migrate_inject_legacy_credentials(
      DataPackService dataPackService,
      EntityManager entityManager,
      SecretsProviderResolver secretsProviderResolver,
      TagService tagService,
      CredentialService credentialService,
      StepService stepService,
      ObjectMapper objectMapper) {
    super(dataPackService);
    this.entityManager = entityManager;
    this.secretsProviderResolver = secretsProviderResolver;
    this.tagService = tagService;
    this.credentialService = credentialService;
    this.stepService = stepService;
    // The content carries many keys that are not credential fields.
    this.objectMapper =
        objectMapper.copy().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
  }

  /**
   * What the legacy content of one cloud holds.
   *
   * @param fields the credential fields, under the names of {@link CredentialInput}
   * @param gcpPrivateKey the GCP key file content, null for the other clouds
   * @param keysToRemove the content keys the credential now holds, to strip from the content
   */
  private record LegacyCredential(
      CREDENTIAL_TYPE type,
      CREDENTIAL_AUTH_METHOD method,
      ObjectNode fields,
      String gcpPrivateKey,
      List<String> keysToRemove) {

    /** What makes two credentials the same secret, for deduplication. */
    JsonNode identity() {
      ObjectNode identity = fields.deepCopy();
      identity.put("credential_type", type.name());
      if (gcpPrivateKey != null) {
        identity.put("gcp_private_key", gcpPrivateKey);
      }
      return identity;
    }
  }

  /** The credentials created so far by one run, so that the same secret is stored once. */
  private static final class Run {
    private final SecretsProvider provider;
    private final Map<JsonNode, String> credentialIdsByIdentity = new HashMap<>();
    private final Map<CREDENTIAL_TYPE, Integer> createdByType =
        new EnumMap<>(CREDENTIAL_TYPE.class);
    private String migratedTagId;

    private Run(SecretsProvider provider) {
      this.provider = provider;
    }
  }

  @Override
  protected boolean doProcess(Tenant tenant) {
    Run run = new Run(secretsProviderResolver.resolveLocalProvider(tenant.getId()));
    int injects = migrateInjects(run, tenant);
    int steps = migrateSteps(run, tenant);
    log.info(
        "Migrated the legacy credentials of {} injects and {} chaining step templates.",
        injects,
        steps);
    return true;
  }

  // -- Injects --

  private int migrateInjects(Run run, Tenant tenant) {
    int migrated = 0;
    String afterInjectId = "";
    List<Inject> batch = findBatch(afterInjectId);
    while (!batch.isEmpty()) {
      for (Inject inject : batch) {
        if (migrate(run, tenant, inject)) {
          migrated++;
        }
      }
      entityManager.flush();
      // Written rows are not read again: detach them so a large tenant does not keep every inject
      // in the session, nor have it checked for changes at each flush.
      batch.forEach(entityManager::detach);
      afterInjectId = batch.get(batch.size() - 1).getId();
      batch = findBatch(afterInjectId);
    }
    return migrated;
  }

  private List<Inject> findBatch(String afterInjectId) {
    List<?> ids =
        entityManager
            .createNativeQuery(LEGACY_INJECT_IDS_QUERY)
            .setParameter("afterId", afterInjectId)
            .setParameter("limit", BATCH_SIZE)
            .getResultList();
    if (ids.isEmpty()) {
      return List.of();
    }
    return entityManager
        .createQuery("SELECT i FROM Inject i WHERE i.id IN :ids ORDER BY i.id", Inject.class)
        .setParameter("ids", ids.stream().map(String::valueOf).toList())
        .getResultList();
  }

  private boolean migrate(Run run, Tenant tenant, Inject inject) {
    if (inject.getContent() == null) {
      return false;
    }
    ObjectNode content = inject.getContent().deepCopy();
    if (!hasLegacySecret(content)) {
      return false;
    }
    if (!inject.getSecretReferences().isEmpty()) {
      log.warn("Inject {} already has a credential selected, it is left as is.", inject.getId());
      return false;
    }
    List<String> credentialIds = convertContent(run, tenant, content, "Inject " + inject.getId());
    if (credentialIds.isEmpty()) {
      return false;
    }
    List<SecretReference> credentials = new ArrayList<>();
    credentialIds.forEach(
        id -> credentials.add(entityManager.find(CredentialSecretReference.class, id)));
    inject.setContent(content);
    inject.setSecretReferences(credentials);
    return true;
  }

  // -- Chaining step templates --

  private int migrateSteps(Run run, Tenant tenant) {
    List<Step> updated = new ArrayList<>();
    for (Step step : stepService.findTemplateStepsWithLegacyCloudSecrets(tenant.getId())) {
      migrate(run, tenant, step)
          .ifPresent(
              data -> {
                step.setData(data);
                updated.add(step);
              });
    }
    stepService.saveSteps(updated);
    return updated.size();
  }

  private Optional<String> migrate(Run run, Tenant tenant, Step step) {
    JsonNode data;
    try {
      data = objectMapper.readTree(step.getData());
    } catch (JsonProcessingException e) {
      log.warn("Unreadable data of chaining step {}: left as is.", step.getId());
      return Optional.empty();
    }
    if (!(data instanceof ObjectNode root)
        || !(root.get(STEP_INJECT_CONTENT) instanceof ObjectNode content)
        || !hasLegacySecret(content)) {
      return Optional.empty();
    }
    if (root.path(STEP_SECRET_REFERENCES).size() > 0) {
      log.warn(
          "Chaining step {} already has a credential selected, it is left as is.", step.getId());
      return Optional.empty();
    }
    List<String> credentialIds =
        convertContent(run, tenant, content, "Chaining step " + step.getId());
    if (credentialIds.isEmpty()) {
      return Optional.empty();
    }
    ArrayNode references = root.putArray(STEP_SECRET_REFERENCES);
    credentialIds.forEach(references::add);
    return Optional.of(root.toString());
  }

  // -- Content --

  /**
   * Replaces the legacy secrets of the content by credentials and returns their ids, empty when
   * nothing could be converted, in which case the content is left unchanged.
   */
  private List<String> convertContent(Run run, Tenant tenant, ObjectNode content, String owner) {
    List<String> credentialIds = new ArrayList<>();
    for (LegacyCredential legacy :
        List.of(aws(content), azure(content), gcp(content)).stream()
            .flatMap(Optional::stream)
            .toList()) {
      credentialFor(run, tenant, legacy, owner)
          .ifPresent(
              id -> {
                credentialIds.add(id);
                legacy.keysToRemove().forEach(content::remove);
              });
    }
    if (!credentialIds.isEmpty()) {
      content.put(CREDENTIAL_SOURCE_KEY, CREDENTIAL_SOURCE_CREDENTIAL_MANAGER);
    }
    if (hasLegacySecret(content)) {
      log.warn("{} keeps a legacy secret that cannot become a credential.", owner);
    }
    return credentialIds;
  }

  private Optional<String> credentialFor(
      Run run, Tenant tenant, LegacyCredential legacy, String owner) {
    JsonNode identity = legacy.identity();
    String existing = run.credentialIdsByIdentity.get(identity);
    if (existing != null) {
      return Optional.of(existing);
    }
    int number = run.createdByType.getOrDefault(legacy.type(), 0) + 1;
    ObjectNode fields = legacy.fields().deepCopy();
    fields.put(
        "credential_name", "Migrated %s credential %d".formatted(legacy.type().label(), number));
    fields.put("credential_type", legacy.type().name());
    fields.put("credential_auth_method", legacy.method().name());
    fields.putArray("credential_tags").add(migratedTagId(run, tenant));
    CredentialInput input;
    try {
      input = objectMapper.convertValue(fields, CredentialInput.class);
    } catch (IllegalArgumentException e) {
      // A value no credential field accepts (an AWS region it does not list). The message quotes
      // the value: keep it out of the log.
      log.warn("{} holds a {} value no credential accepts.", owner, legacy.type());
      return Optional.empty();
    }
    // Outside any catch: an exception through the transactional credential service would mark the
    // transaction of the whole datapack rollback-only.
    byte[] gcpKey =
        legacy.gcpPrivateKey() == null
            ? null
            : legacy.gcpPrivateKey().getBytes(StandardCharsets.UTF_8);
    String id =
        credentialService
            .storeCredential(input, run.provider, tenant.getId(), gcpKey, null)
            .getId();
    run.credentialIdsByIdentity.put(identity, id);
    run.createdByType.put(legacy.type(), number);
    return Optional.of(id);
  }

  private String migratedTagId(Run run, Tenant tenant) {
    if (run.migratedTagId == null) {
      TagCreateInput input = new TagCreateInput();
      input.setName(MIGRATED_TAG_NAME);
      input.setColor(MIGRATED_TAG_COLOR);
      run.migratedTagId = tagService.upsertTag(input, tenant.getId()).getId();
    }
    return run.migratedTagId;
  }

  // -- Reading the legacy content --
  // A secret is recognized by its secret field alone: an inject that only carries a key id is
  // left untouched. Fields keep the names of the credential input, which the content shares.

  private static boolean hasLegacySecret(ObjectNode content) {
    return text(content, AWS_SECRET_ACCESS_KEY) != null
        || text(content, AZURE_CLIENT_SECRET) != null
        || gcpKey(content) != null;
  }

  private Optional<LegacyCredential> aws(ObjectNode content) {
    if (text(content, AWS_SECRET_ACCESS_KEY) == null
        || text(content, "aws_access_key_id") == null) {
      return Optional.empty();
    }
    ObjectNode fields = pick(content, "aws_access_key_id", AWS_SECRET_ACCESS_KEY);
    copy(content, fields, "aws_session_token", "aws_account_id", "aws_endpoint_url");
    String region = text(content, "aws_region");
    // An explicit region the credential does not know makes the conversion refuse the secret.
    fields.put("aws_default_region", region != null ? region : DEFAULT_AWS_REGION);
    return Optional.of(
        new LegacyCredential(
            CREDENTIAL_TYPE.CLOUD_AWS,
            CREDENTIAL_AUTH_METHOD.AWS_ACCESS_KEY,
            fields,
            null,
            List.of("aws_access_key_id", AWS_SECRET_ACCESS_KEY, "aws_session_token")));
  }

  private Optional<LegacyCredential> azure(ObjectNode content) {
    if (text(content, AZURE_CLIENT_SECRET) == null
        || text(content, "azure_client_id") == null
        || text(content, "azure_tenant_id") == null) {
      return Optional.empty();
    }
    ObjectNode fields =
        pick(
            content,
            "azure_client_id",
            AZURE_CLIENT_SECRET,
            "azure_tenant_id",
            "azure_subscription_id");
    fields.put("azure_environment", azureEnvironment(text(content, "azure_provider")));
    return Optional.of(
        new LegacyCredential(
            CREDENTIAL_TYPE.CLOUD_AZURE,
            CREDENTIAL_AUTH_METHOD.AZURE_SERVICE_PRINCIPAL,
            fields,
            null,
            List.of("azure_client_id", AZURE_CLIENT_SECRET, "azure_tenant_id")));
  }

  private Optional<LegacyCredential> gcp(ObjectNode content) {
    String privateKeyJson = gcpKey(content);
    if (privateKeyJson == null) {
      return Optional.empty();
    }
    return Optional.of(
        new LegacyCredential(
            CREDENTIAL_TYPE.CLOUD_GCP,
            CREDENTIAL_AUTH_METHOD.GCP_SERVICE_ACCOUNT,
            pick(content, "gcp_project_id"),
            privateKeyJson,
            List.of(GCP_SERVICE_ACCOUNT_JSON, GCP_SERVICE_ACCOUNT_KEY)));
  }

  /** Prowler names the key {@code gcp_service_account_json}, Stratus {@code ..._key}. */
  private static String gcpKey(ObjectNode content) {
    String json = text(content, GCP_SERVICE_ACCOUNT_JSON);
    return json != null ? json : text(content, GCP_SERVICE_ACCOUNT_KEY);
  }

  /** The legacy field held the portal URL of the cloud, the credential holds its name. */
  private static String azureEnvironment(String value) {
    if (value == null) {
      return DEFAULT_AZURE_ENVIRONMENT;
    }
    for (String name : AzureEnvironments.names()) {
      if (name.equalsIgnoreCase(value)) {
        return name;
      }
    }
    String url = value.toLowerCase(Locale.ROOT);
    if (url.contains("azure.cn")) {
      return "AzureChinaCloud";
    }
    if (url.contains("azure.us")) {
      return "AzureUSGovernment";
    }
    if (url.contains("microsoftazure.de")) {
      return "AzureGermanCloud";
    }
    return DEFAULT_AZURE_ENVIRONMENT;
  }

  private static ObjectNode pick(ObjectNode content, String... keys) {
    ObjectNode fields = content.objectNode();
    copy(content, fields, keys);
    return fields;
  }

  private static void copy(ObjectNode content, ObjectNode fields, String... keys) {
    for (String key : keys) {
      String value = text(content, key);
      if (value != null) {
        fields.put(key, value);
      }
    }
  }

  private static String text(ObjectNode content, String key) {
    JsonNode node = content.get(key);
    if (node == null || !node.isValueNode() || node.isNull()) {
      return null;
    }
    String value = node.asText().trim();
    return value.isEmpty() ? null : value;
  }
}
