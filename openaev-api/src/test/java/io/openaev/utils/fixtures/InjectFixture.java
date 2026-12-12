package io.openaev.utils.fixtures;

import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS;
import static io.openaev.injectors.email.EmailContract.EMAIL_DEFAULT;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.*;
import io.openaev.injectors.challenge.model.ChallengeContent;
import io.openaev.rest.atomic_testing.form.AtomicTestingInput;
import io.openaev.rest.inject.form.DirectInjectInput;
import io.openaev.rest.inject.form.InjectDocumentInput;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class InjectFixture {

  public static final String INJECT_EMAIL_NAME = "Test email inject";
  public static final String INJECT_CHALLENGE_NAME = "Test challenge inject";

  public static AtomicTestingInput createAtomicTesting(String title, String documentId) {
    AtomicTestingInput input = new AtomicTestingInput();
    input.setInjectorContract(EMAIL_DEFAULT);
    input.setContent(injectContent());
    input.setTitle(title);
    input.setAllTeams(false);
    if (documentId != null) {
      InjectDocumentInput documentInput = new InjectDocumentInput();
      documentInput.setDocumentId(documentId);
      documentInput.setAttached(true);
      input.setDocuments(List.of(documentInput));
    }
    return input;
  }

  public static DirectInjectInput createDirectInjectInput(
      String injectorContractId, List<String> userIds) {
    DirectInjectInput input = new DirectInjectInput();
    input.setTitle("Direct inject");
    input.setInjectorContract(injectorContractId);
    input.setContent(JsonNodeFactory.instance.objectNode());
    input.setUserIds(userIds);
    return input;
  }

  public static Inject createInject(InjectorContract injectorContract, String title) {
    Inject inject = createInjectWithTitle(title);
    inject.setInjectorContract(injectorContract);
    inject.setEnabled(true);
    inject.setDependsDuration(0L);
    inject.setContent(injectContent());
    return inject;
  }

  public static Inject createInjectWithManualExpectation(
      InjectorContract injectorContract, String title, String manualExpectationTitle) {
    Inject inject = createInjectWithTitle(title);
    inject.setInjectorContract(injectorContract);
    inject.setEnabled(true);
    inject.setDependsDuration(0L);
    inject.setContent(injectContent(manualExpectationTitle));
    return inject;
  }

  private static ObjectNode injectContent() {
    ObjectMapper objectMapper = new ObjectMapper();
    ObjectNode injectContent = objectMapper.createObjectNode();
    injectContent.set(
        CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS,
        objectMapper.convertValue(
            List.of(
                ExpectationFixture.createExpectation(
                    BaseInjectExpectation.EXPECTATION_TYPE.MANUAL)),
            ArrayNode.class));
    return injectContent;
  }

  private static ObjectNode injectContent(String expectationName) {
    ObjectMapper objectMapper = new ObjectMapper();
    ObjectNode injectContent = objectMapper.createObjectNode();
    injectContent.set(
        CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS,
        objectMapper.convertValue(
            List.of(
                ExpectationFixture.createExpectation(
                    BaseInjectExpectation.EXPECTATION_TYPE.MANUAL, expectationName)),
            ArrayNode.class));
    return injectContent;
  }

  public static Inject createTechnicalInject(
      InjectorContract injectorContract, String title, Asset asset) {
    Inject inject = newInject();
    inject.setTitle(title);
    inject.setInjectorContract(injectorContract);
    inject.setAssets(List.of(asset));
    inject.setEnabled(true);
    inject.setDependsDuration(0L);
    return inject;
  }

  public static Inject createTechnicalInjectWithAssetGroup(
      InjectorContract injectorContract, String title, AssetGroup assetGroup) {
    Inject inject = newInject();
    inject.setTitle(title);
    inject.setInjectorContract(injectorContract);
    inject.setAssetGroups(List.of(assetGroup));
    inject.setEnabled(true);
    inject.setDependsDuration(0L);
    return inject;
  }

  public static Inject getInjectWithoutContract() {
    Inject inject = createInjectWithTitle(INJECT_EMAIL_NAME);
    inject.setEnabled(true);
    inject.setDependsDuration(0L);
    return inject;
  }

  public static Inject getInjectWithAllTeams() {
    Inject inject = createInjectWithTitle(INJECT_EMAIL_NAME);
    inject.setEnabled(true);
    inject.setDependsDuration(0L);
    inject.setAllTeams(true);
    return inject;
  }

  public static Inject getDefaultInject() {
    Inject inject = createInjectWithDefaultTitle();
    inject.setEnabled(true);
    inject.setDependsDuration(0L);
    return inject;
  }

  public static Inject getDefaultInjectWithDuration(long duration) {
    Inject inject = createInjectWithDefaultTitle();
    inject.setEnabled(true);
    inject.setDependsDuration(duration);
    return inject;
  }

  public static Inject getInjectForEmailContract(InjectorContract injectorContract) {
    return createInject(injectorContract, INJECT_EMAIL_NAME);
  }

  public static Inject createDefaultInjectChallenge(
      InjectorContract injectorContract, ObjectMapper objectMapper, List<String> challengeIds) {
    Inject inject = createInject(injectorContract, INJECT_CHALLENGE_NAME);

    ChallengeContent content = new ChallengeContent();
    content.setChallenges(challengeIds);
    inject.setContent(objectMapper.valueToTree(content));
    return inject;
  }

  public static Inject createInjectWithPayloadArg(Map<String, Object> payloadArguments) {
    Inject inject = createInjectWithTitle("Inject title");
    ObjectMapper objectMapper = new ObjectMapper();
    ObjectNode injectContent = objectMapper.createObjectNode();
    payloadArguments.forEach(
        (key, value) -> injectContent.set(key, objectMapper.convertValue(value, JsonNode.class)));

    payloadArguments.forEach(
        (key, value) -> {
          if (value instanceof String) {
            injectContent.set(key, objectMapper.convertValue(value, JsonNode.class));
          } else if (value instanceof List) {
            ArrayNode arrayNode = objectMapper.createArrayNode();
            (((List<?>) value).stream().toList()).forEach(item -> arrayNode.add(item.toString()));
            injectContent.set(key, arrayNode);
          } else {
            throw new IllegalArgumentException("Unsupported type for key: " + key);
          }
        });

    inject.setContent(injectContent);
    return inject;
  }

  public static Inject createInjectWithPayloadArg(
      InjectorContract injectorContract, Map<String, Object> payloadArguments) {

    Inject inject = createInjectWithPayloadArg(payloadArguments);
    inject.setInjectorContract(injectorContract);
    return inject;
  }

  private static Inject createInjectWithDefaultTitle() {
    return createInjectWithTitle(null);
  }

  private static Inject createInjectWithTitle(String title) {
    String new_title = title == null ? "inject-%s".formatted(UUID.randomUUID()) : title;
    Inject inject = newInject();
    inject.setDependsDuration(0L);
    inject.setTitle(new_title);
    return inject;
  }

  /**
   * An inject carries the tenant of its parent row. A fixture knows no parent, so it takes the
   * default tenant; a test that attaches the inject to a row of another tenant sets that tenant on
   * the inject.
   */
  private static Inject newInject() {
    Inject inject = new Inject();
    inject.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    return inject;
  }
}
