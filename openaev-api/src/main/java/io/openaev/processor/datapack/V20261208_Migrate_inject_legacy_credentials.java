package io.openaev.processor.datapack;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.AwsRegion;
import io.openaev.database.model.AzureEnvironments;
import io.openaev.database.model.CredentialSecretReference;
import io.openaev.database.model.CredentialSecretReference.CREDENTIAL_AUTH_METHOD;
import io.openaev.database.model.CredentialSecretReference.CREDENTIAL_TYPE;
import io.openaev.database.model.Inject;
import io.openaev.database.model.SecretReference;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Tenant;
import io.openaev.rest.tag.TagService;
import io.openaev.rest.tag.form.TagCreateInput;
import io.openaev.secrets.provider.SecretStoreRequest;
import io.openaev.secrets.provider.SecretsProvider;
import io.openaev.secrets.provider.SecretsProviderResolver;
import io.openaev.service.DataPackService;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Moves the plaintext cloud secrets that injects kept in their content (AWS access key, Azure
 * service principal, GCP service account) into credentials selected on the inject, the way the
 * credential selection of the inject form does. An identical secret becomes one credential shared
 * by its injects, tagged {@value #MIGRATED_TAG_NAME}. A secret that cannot become a valid
 * credential stays in its inject, which is logged by id without any value.
 */
@Component
@Slf4j
public class V20261208_Migrate_inject_legacy_credentials extends DataPack {

  private static final String MIGRATED_TAG_NAME = "migrated";
  private static final String MIGRATED_TAG_COLOR = "#9e9e9e";
  private static final int BATCH_SIZE = 100;

  private static final String CREDENTIAL_SOURCE_KEY = "credential_source";
  private static final String CREDENTIAL_SOURCE_CREDENTIAL_MANAGER = "credential_manager";

  private static final String AWS_SECRET_ACCESS_KEY = "aws_secret_access_key";
  private static final String AWS_ACCESS_KEY_ID = "aws_access_key_id";
  private static final String AWS_SESSION_TOKEN = "aws_session_token";
  private static final String AWS_REGION = "aws_region";
  private static final String AWS_ACCOUNT_ID = "aws_account_id";
  private static final String AWS_ENDPOINT_URL = "aws_endpoint_url";
  private static final String AZURE_CLIENT_SECRET = "azure_client_secret";
  private static final String AZURE_CLIENT_ID = "azure_client_id";
  private static final String AZURE_TENANT_ID = "azure_tenant_id";
  private static final String AZURE_SUBSCRIPTION_ID = "azure_subscription_id";
  private static final String AZURE_PROVIDER = "azure_provider";
  private static final String GCP_SERVICE_ACCOUNT_JSON = "gcp_service_account_json";
  private static final String GCP_SERVICE_ACCOUNT_KEY = "gcp_service_account_key";
  private static final String GCP_PROJECT_ID = "gcp_project_id";

  private static final AwsRegion DEFAULT_AWS_REGION = AwsRegion.US_EAST_1;
  private static final String DEFAULT_AZURE_ENVIRONMENT = "AzureCloud";

  // Native: a LIKE prefilter over the raw JSON text, which JPQL cannot express on the converted
  // content attribute. Read-only, so no listener side effect is lost. An empty value still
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

  public V20261208_Migrate_inject_legacy_credentials(
      DataPackService dataPackService,
      EntityManager entityManager,
      SecretsProviderResolver secretsProviderResolver,
      TagService tagService) {
    super(dataPackService);
    this.entityManager = entityManager;
    this.secretsProviderResolver = secretsProviderResolver;
    this.tagService = tagService;
  }

  /**
   * One credential found in a content.
   *
   * @param identity what makes two credentials the same secret, for deduplication
   * @param keysToRemove the content keys the credential now holds, to strip from the content
   */
  private record LegacyCredential(
      CREDENTIAL_TYPE type,
      CREDENTIAL_AUTH_METHOD method,
      List<String> identity,
      SecretStoreRequest request,
      List<String> keysToRemove) {}

  /** The credentials created so far by one run, so that the same secret is stored once. */
  private static final class Run {
    private final SecretsProvider provider;
    private final Map<List<String>, CredentialSecretReference> credentialsByIdentity =
        new HashMap<>();
    private final Map<CREDENTIAL_TYPE, Integer> createdByType =
        new EnumMap<>(CREDENTIAL_TYPE.class);
    private Set<Tag> migratedTag;

    private Run(SecretsProvider provider) {
      this.provider = provider;
    }
  }

  @Override
  protected boolean doProcess(Tenant tenant) {
    Run run = new Run(secretsProviderResolver.resolveLocalProvider(tenant.getId()));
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
      afterInjectId = batch.get(batch.size() - 1).getId();
      batch = findBatch(afterInjectId);
    }
    log.info("Migrated the legacy credentials of {} injects.", migrated);
    return true;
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
    List<LegacyCredential> legacyCredentials = new ArrayList<>();
    collect(
        "AWS", aws(content), hasValue(content, AWS_SECRET_ACCESS_KEY), inject, legacyCredentials);
    collect(
        "Azure", azure(content), hasValue(content, AZURE_CLIENT_SECRET), inject, legacyCredentials);
    collect("GCP", gcp(content), gcpKey(content) != null, inject, legacyCredentials);
    if (legacyCredentials.isEmpty()) {
      return false;
    }
    if (!inject.getSecretReferences().isEmpty()) {
      log.warn("Inject {} already has a credential selected, it is left as is.", inject.getId());
      return false;
    }

    List<SecretReference> secretReferences = new ArrayList<>();
    for (LegacyCredential legacy : legacyCredentials) {
      credentialFor(run, tenant, legacy)
          .ifPresent(
              credential -> {
                secretReferences.add(credential);
                legacy.keysToRemove().forEach(content::remove);
              });
    }
    if (secretReferences.isEmpty()) {
      return false;
    }
    if (content.has(CREDENTIAL_SOURCE_KEY)) {
      content.put(CREDENTIAL_SOURCE_KEY, CREDENTIAL_SOURCE_CREDENTIAL_MANAGER);
    }
    inject.setContent(content);
    inject.setSecretReferences(secretReferences);
    return true;
  }

  private Optional<CredentialSecretReference> credentialFor(
      Run run, Tenant tenant, LegacyCredential legacy) {
    CredentialSecretReference existing = run.credentialsByIdentity.get(legacy.identity());
    if (existing != null) {
      return Optional.of(existing);
    }
    int number = run.createdByType.getOrDefault(legacy.type(), 0) + 1;
    CredentialSecretReference credential = new CredentialSecretReference();
    credential.setName("Migrated %s credential %d".formatted(cloudLabel(legacy.type()), number));
    credential.setTags(migratedTag(run, tenant));
    credential.setCredentialType(legacy.type());
    credential.setCredentialAuthMethod(legacy.method());
    credential.setConnectorInstanceId(run.provider.getId());
    credential.setTenant(new Tenant(tenant.getId()));
    credential.setStatus(SecretReference.SECRET_STATUS.UNSET);
    try {
      CredentialSecretReference stored =
          (CredentialSecretReference) run.provider.store(credential, legacy.request());
      run.credentialsByIdentity.put(legacy.identity(), stored);
      run.createdByType.put(legacy.type(), number);
      return Optional.of(stored);
    } catch (IllegalArgumentException e) {
      log.warn("A {} secret could not become a credential: {}", legacy.type(), e.getMessage());
      return Optional.empty();
    }
  }

  private Set<Tag> migratedTag(Run run, Tenant tenant) {
    if (run.migratedTag == null) {
      TagCreateInput input = new TagCreateInput();
      input.setName(MIGRATED_TAG_NAME);
      input.setColor(MIGRATED_TAG_COLOR);
      run.migratedTag = Set.of(tagService.upsertTag(input, tenant.getId()));
    }
    return new HashSet<>(run.migratedTag);
  }

  private static String cloudLabel(CREDENTIAL_TYPE type) {
    return switch (type) {
      case CLOUD_AWS -> "AWS";
      case CLOUD_AZURE -> "Azure";
      case CLOUD_GCP -> "GCP";
      case IDENTITY -> "identity";
    };
  }

  // -- Reading the legacy content --
  // A secret is recognized by its secret field alone: an inject that only carries a key id is
  // left untouched, and one whose secret lacks a mandatory companion is logged and left as is.

  private void collect(
      String cloud,
      Optional<LegacyCredential> credential,
      boolean secretSet,
      Inject inject,
      List<LegacyCredential> legacyCredentials) {
    if (credential.isPresent()) {
      legacyCredentials.add(credential.get());
    } else if (secretSet) {
      log.warn("Inject {} holds an incomplete {} secret, it is left as is.", inject.getId(), cloud);
    }
  }

  private static Optional<LegacyCredential> aws(ObjectNode content) {
    String secret = text(content, AWS_SECRET_ACCESS_KEY);
    String keyId = text(content, AWS_ACCESS_KEY_ID);
    if (secret == null || keyId == null) {
      return Optional.empty();
    }
    AwsRegion region = awsRegion(text(content, AWS_REGION));
    String sessionToken = text(content, AWS_SESSION_TOKEN);
    String accountId = text(content, AWS_ACCOUNT_ID);
    String endpointUrl = text(content, AWS_ENDPOINT_URL);
    SecretStoreRequest request =
        SecretStoreRequest.builder()
            .awsDefaultRegion(region)
            .awsAccessKeyId(keyId)
            .awsSecretAccessKey(secret)
            .awsSessionToken(sessionToken)
            .awsAccountId(accountId)
            .awsEndpointUrl(endpointUrl)
            .build();
    return Optional.of(
        new LegacyCredential(
            CREDENTIAL_TYPE.CLOUD_AWS,
            CREDENTIAL_AUTH_METHOD.AWS_ACCESS_KEY,
            Arrays.asList(
                "aws", region.code(), keyId, secret, sessionToken, accountId, endpointUrl),
            request,
            List.of(AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY, AWS_SESSION_TOKEN)));
  }

  private static Optional<LegacyCredential> azure(ObjectNode content) {
    String secret = text(content, AZURE_CLIENT_SECRET);
    String clientId = text(content, AZURE_CLIENT_ID);
    String tenantId = text(content, AZURE_TENANT_ID);
    if (secret == null || clientId == null || tenantId == null) {
      return Optional.empty();
    }
    String environment = azureEnvironment(text(content, AZURE_PROVIDER));
    String subscriptionId = text(content, AZURE_SUBSCRIPTION_ID);
    SecretStoreRequest request =
        SecretStoreRequest.builder()
            .azureEnvironment(environment)
            .azureClientId(clientId)
            .azureClientSecret(secret)
            .azureTenantId(tenantId)
            .azureSubscriptionId(subscriptionId)
            .build();
    return Optional.of(
        new LegacyCredential(
            CREDENTIAL_TYPE.CLOUD_AZURE,
            CREDENTIAL_AUTH_METHOD.AZURE_SERVICE_PRINCIPAL,
            Arrays.asList("azure", environment, clientId, secret, tenantId, subscriptionId),
            request,
            List.of(AZURE_CLIENT_ID, AZURE_CLIENT_SECRET, AZURE_TENANT_ID)));
  }

  private static Optional<LegacyCredential> gcp(ObjectNode content) {
    String privateKeyJson = gcpKey(content);
    if (privateKeyJson == null) {
      return Optional.empty();
    }
    String projectId = text(content, GCP_PROJECT_ID);
    SecretStoreRequest request =
        SecretStoreRequest.builder()
            .gcpPrivateKeyJson(privateKeyJson.getBytes(StandardCharsets.UTF_8))
            .gcpProjectId(projectId)
            .build();
    return Optional.of(
        new LegacyCredential(
            CREDENTIAL_TYPE.CLOUD_GCP,
            CREDENTIAL_AUTH_METHOD.GCP_SERVICE_ACCOUNT,
            Arrays.asList("gcp", privateKeyJson, projectId),
            request,
            List.of(GCP_SERVICE_ACCOUNT_JSON, GCP_SERVICE_ACCOUNT_KEY)));
  }

  /** Prowler names the key {@code gcp_service_account_json}, Stratus {@code ..._key}. */
  private static String gcpKey(ObjectNode content) {
    String json = text(content, GCP_SERVICE_ACCOUNT_JSON);
    return json != null ? json : text(content, GCP_SERVICE_ACCOUNT_KEY);
  }

  private static AwsRegion awsRegion(String value) {
    if (value == null) {
      return DEFAULT_AWS_REGION;
    }
    try {
      return AwsRegion.fromJson(value);
    } catch (IllegalArgumentException e) {
      return DEFAULT_AWS_REGION;
    }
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

  private static boolean hasValue(ObjectNode content, String key) {
    return text(content, key) != null;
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
