package io.openaev.importer;

import static io.openaev.importer.ScenarioArchiveTestSupport.contentName;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Article;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Challenge;
import io.openaev.database.model.Document;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.WorkflowStatus;
import io.openaev.database.repository.ChallengeRepository;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.database.repository.StepRepository;
import io.openaev.database.repository.WorkflowRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.importer.ScenarioArchiveTestSupport.ArchiveDocument;
import io.openaev.service.FileService;
import io.openaev.utils.constants.Constants;
import io.openaev.utils.mockUser.WithMockUser;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Archive import links each document once to the object that references it")
class ImportedDocumentLinksTest extends IntegrationTest {

  private static final String TENANT = Tenant.DEFAULT_TENANT_UUID;
  private static final String IMPORT_URI = TENANT_SCENARIO_URI + "/import";

  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper mapper;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private ChallengeRepository challengeRepository;
  @Autowired private WorkflowRepository workflowRepository;
  @Autowired private StepRepository stepRepository;
  @Autowired private FileService fileService;
  @Autowired private ScenarioArchiveTestSupport archives;

  // A workflow is imported only with an active enterprise licence.
  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private SameBytesEntries entries;

  @BeforeEach
  void prepareEntries() {
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);
    entries =
        new SameBytesEntries(
            "links-" + UUID.randomUUID(),
            UUID.randomUUID().toString(),
            UUID.randomUUID().toString(),
            "entry-" + UUID.randomUUID());
  }

  @AfterEach
  void removeStoredFile() throws Exception {
    fileService.deleteFile(TENANT, contentName(entries.content()));
  }

  @Nested
  @DisplayName("Two entries with the same bytes, both referenced by one object")
  class SameBytesReferences {

    @Test
    @WithMockUser(withCapabilities = Capability.MANAGE_ASSESSMENT, autoJoinDefaultTenant = true)
    void given_challengeReferencingBothEntries_should_linkTheDocumentOnce() throws Exception {
      // Arrange
      String challengeName = "challenge-" + UUID.randomUUID();
      MockMultipartFile archive =
          archive(root -> root.putArray("scenario_challenges").add(challenge(challengeName)));

      // Act
      Throwable failure = importFailure(archive);

      // Assert
      assertThat(failure).isNull();
      assertThat(challengeDocumentIds(challengeName)).containsExactly(importedDocumentId());
    }

    @Test
    @WithMockUser(withCapabilities = Capability.MANAGE_ASSESSMENT, autoJoinDefaultTenant = true)
    void given_articleReferencingBothEntries_should_linkTheDocumentOnce() throws Exception {
      // Arrange
      String articleName = "article-" + UUID.randomUUID();
      String channelId = UUID.randomUUID().toString();
      MockMultipartFile archive =
          archive(
              root -> {
                root.putArray("scenario_channels").add(channel(channelId));
                root.putArray("scenario_articles").add(article(articleName, channelId));
              });

      // Act
      Throwable failure = importFailure(archive);

      // Assert
      assertThat(failure).isNull();
      assertThat(articleDocumentIds(articleName)).containsExactly(importedDocumentId());
    }

    @Test
    @WithMockUser(withCapabilities = Capability.MANAGE_ASSESSMENT, autoJoinDefaultTenant = true)
    void given_workflowStepReferencingBothEntries_should_keepOneAttachedLink() throws Exception {
      // Arrange
      MockMultipartFile archive = archive(root -> root.set("scenario_workflow", workflow()));

      // Act
      Throwable failure = importFailure(archive);

      // Assert
      assertThat(failure).isNull();
      assertThat(stepDocumentLinks())
          .containsExactly(new StepDocumentLink(importedDocumentId(), true));
    }
  }

  /** Two documents of the archive, under two entry keys holding the same bytes. */
  private record SameBytesEntries(
      String scenarioName, String firstDocumentId, String secondDocumentId, String content) {

    String firstDocumentName() {
      return scenarioName + "-first.txt";
    }
  }

  private record StepDocumentLink(String documentId, boolean attached) {}

  // -- Archive --

  private ObjectNode challenge(String name) {
    ObjectNode challenge = mapper.createObjectNode();
    challenge.put("challenge_id", UUID.randomUUID().toString());
    challenge.put("challenge_name", name);
    challenge.put("challenge_category", "category");
    challenge.put("challenge_content", "content");
    challenge.put("challenge_score", 10);
    challenge.put("challenge_max_attempts", 1);
    challenge.set("challenge_documents", bothDocumentIds());
    challenge
        .putArray("challenge_flags")
        .addObject()
        .put("flag_type", "VALUE")
        .put("flag_value", "flag");
    challenge.putArray("challenge_tags");
    return challenge;
  }

  private ObjectNode channel(String channelId) {
    ObjectNode channel = mapper.createObjectNode();
    channel.put("channel_id", channelId);
    channel.put("channel_name", "channel-" + UUID.randomUUID());
    channel.put("channel_type", "newspaper");
    channel.put("channel_description", "description");
    channel.put("channel_mode", "title");
    List.of(
            "primary_color_dark",
            "primary_color_light",
            "secondary_color_dark",
            "secondary_color_light")
        .forEach(color -> channel.put("channel_" + color, "#000000"));
    channel.putNull("channel_logo_dark");
    channel.putNull("channel_logo_light");
    return channel;
  }

  private ObjectNode article(String name, String channelId) {
    ObjectNode article = mapper.createObjectNode();
    article.put("article_id", UUID.randomUUID().toString());
    article.put("article_name", name);
    article.put("article_content", "content");
    article.put("article_author", "author");
    article.put("article_shares", 0);
    article.put("article_likes", 0);
    article.put("article_comments", 0);
    article.set("article_documents", bothDocumentIds());
    article.put("article_channel", channelId);
    return article;
  }

  /** A workflow of one step that attaches the second document only. */
  private ObjectNode workflow() {
    ObjectNode stepData = mapper.createObjectNode();
    stepData.put("inject_id", UUID.randomUUID().toString());
    stepData.put("inject_title", "step");
    ArrayNode links = stepData.putArray("inject_documents");
    links.addObject().put("document_id", entries.firstDocumentId()).put("document_attached", false);
    links.addObject().put("document_id", entries.secondDocumentId()).put("document_attached", true);
    ObjectNode step = mapper.createObjectNode();
    step.put("step_id", UUID.randomUUID().toString());
    step.put("step_action_class", "INJECT_EXECUTION");
    step.put("step_limit_execution", 1);
    step.set("step_data", stepData);
    step.putArray("step_conditions");
    ObjectNode workflow = mapper.createObjectNode();
    workflow.put("workflow_version", 2);
    workflow.putArray("workflow_scope_rules");
    workflow.putArray("workflow_scope_variables");
    workflow.putArray("workflow_steps").add(step);
    return workflow;
  }

  private ArrayNode bothDocumentIds() {
    return mapper.createArrayNode().add(entries.firstDocumentId()).add(entries.secondDocumentId());
  }

  /** A scenario export with the two documents; {@code references} adds what links them. */
  private MockMultipartFile archive(Consumer<ObjectNode> references) throws IOException {
    List<ArchiveDocument> documents =
        List.of(
            new ArchiveDocument(
                entries.firstDocumentId(), entries.firstDocumentName(), "first.txt"),
            new ArchiveDocument(
                entries.secondDocumentId(), entries.scenarioName() + "-second.txt", "second.txt"));
    return archives.scenarioArchive(
        entries.scenarioName(),
        documents,
        List.of("first.txt", "second.txt"),
        entries.content(),
        references);
  }

  private ResultActions doImport(MockMultipartFile archive) throws Exception {
    return mvc.perform(multipart(IMPORT_URI, TENANT).file(archive).with(csrf()));
  }

  /** What made the import fail, an unhandled error or a status other than 2xx; null on success. */
  private Throwable importFailure(MockMultipartFile archive) {
    return catchThrowable(() -> doImport(archive).andExpect(status().is2xxSuccessful()));
  }

  // -- Reads, in the tenant that owns the rows --

  private String importedDocumentId() {
    return archives.read(TENANT, () -> importedDocument().getId());
  }

  private List<String> challengeDocumentIds(String challengeName) {
    return archives.read(
        TENANT,
        () ->
            challengeRepository.findByNameIgnoreCaseAndTenantId(challengeName, TENANT).stream()
                .map(Challenge::getDocuments)
                .flatMap(List::stream)
                .map(Document::getId)
                .toList());
  }

  private List<String> articleDocumentIds(String articleName) {
    return archives.read(
        TENANT,
        () ->
            importedScenario().getArticles().stream()
                .filter(article -> articleName.equals(article.getName()))
                .map(Article::getDocuments)
                .flatMap(List::stream)
                .map(Document::getId)
                .toList());
  }

  private List<StepDocumentLink> stepDocumentLinks() throws IOException {
    String stepData =
        archives.read(
            TENANT,
            () -> {
              String workflowId =
                  workflowRepository
                      .findByScenario_IdAndStatus(
                          importedScenario().getId(), WorkflowStatus.TEMPLATE)
                      .getFirst()
                      .getId();
              return stepRepository
                  .findAllByStepTemplateIdIsNullAndWorkflowId(workflowId)
                  .getFirst()
                  .getData();
            });
    List<StepDocumentLink> links = new ArrayList<>();
    for (JsonNode link : mapper.readTree(stepData).path("inject_documents")) {
      links.add(
          new StepDocumentLink(
              link.path("document_id").asText(), link.path("document_attached").asBoolean()));
    }
    return links;
  }

  private Document importedDocument() {
    return documentRepository
        .findFirstByNameAndTenantIdOrderByIdAsc(entries.firstDocumentName(), TENANT)
        .orElseThrow();
  }

  private Scenario importedScenario() {
    String scenarioName = entries.scenarioName() + Constants.IMPORTED_OBJECT_NAME_SUFFIX;
    return importedDocument().getScenarios().stream()
        .filter(scenario -> scenarioName.equals(scenario.getName()))
        .findFirst()
        .orElseThrow();
  }
}
