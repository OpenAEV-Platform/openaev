package io.openaev.architecture;

import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static io.openaev.utils.ExportFileNameUtils.SCENARIO_ENTRY;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Article;
import io.openaev.database.model.Channel;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Organization;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.ZipUtils;
import io.openaev.utils.fixtures.ArticleFixture;
import io.openaev.utils.fixtures.ChannelFixture;
import io.openaev.utils.fixtures.DocumentFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.OrganizationFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.VariableFixture;
import io.openaev.utils.fixtures.composers.ArticleComposer;
import io.openaev.utils.fixtures.composers.ChannelComposer;
import io.openaev.utils.fixtures.composers.DocumentComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.OrganizationComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TagComposer;
import io.openaev.utils.fixtures.composers.TeamComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.fixtures.composers.VariableComposer;
import io.openaev.utils.mockUser.WithMockUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** Pins the JSON of a scenario export, which other platforms and later releases import. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Scenario exports keep their reference JSON")
class ScenarioExportReferenceTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantIsolationHelper;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private TagComposer tagComposer;
  @Autowired private DocumentComposer documentComposer;
  @Autowired private TeamComposer teamComposer;
  @Autowired private VariableComposer variableComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private InjectorFixture injectorFixture;
  @Autowired private UserComposer userComposer;
  @Autowired private OrganizationComposer organizationComposer;
  @Autowired private ArticleComposer articleComposer;
  @Autowired private ChannelComposer channelComposer;

  @BeforeEach
  void setUp() {
    tenantIsolationHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
    scenarioComposer.reset();
    injectComposer.reset();
    tagComposer.reset();
    documentComposer.reset();
    teamComposer.reset();
    variableComposer.reset();
    injectorContractComposer.reset();
    userComposer.reset();
    organizationComposer.reset();
    articleComposer.reset();
    channelComposer.reset();
  }

  /** An inject with a fixed content: the fixture's content holds a date taken from the clock. */
  private static Inject referenceInject() throws Exception {
    Inject inject = InjectFixture.getDefaultInject();
    inject.setTitle("reference-inject");
    inject.setContent(
        (ObjectNode)
            new ObjectMapper()
                .readTree(
                    "{\"subject\": \"reference\", \"body\": \"<p>reference</p>\", \"expectations\": []}"));
    return inject;
  }

  /** A team with one player, who belongs to an organization. */
  private TeamComposer.Composer referenceTeam() {
    Organization organization = OrganizationFixture.createOrganization();
    organization.setName("reference-organization");
    return teamComposer
        .forTeam(TeamFixture.createTeamWithName("reference-team"))
        .withUser(
            userComposer
                .forUser(UserFixture.getUser("Reference", "Player", "reference-player@openaev.io"))
                .withOrganization(organizationComposer.forOrganization(organization)));
  }

  /** An article published in a channel. */
  private ArticleComposer.Composer referenceArticle() {
    Article article = ArticleFixture.getDefaultArticle();
    article.setName("reference-article");
    Channel channel = ChannelFixture.getChannel();
    channel.setName("reference-channel");
    return articleComposer.forArticle(article).withChannel(channelComposer.forChannel(channel));
  }

  @Nested
  @DisplayName("Export with teams, players and variable values")
  class ExportWithTeamsAndPlayers {

    @Test
    @Tag("rfc_oaev_0002_tst_020")
    @DisplayName(
        "given a scenario with a team, a player, an article and an inject, when exported, then"
            + " its JSON matches the reference")
    void given_a_composed_scenario_should_export_the_reference_json() throws Exception {
      // Arrange
      Scenario scenario =
          scenarioComposer
              .forScenario(ScenarioFixture.createDefaultCrisisScenario())
              .withInject(
                  injectComposer
                      .forInject(referenceInject())
                      .withInjectorContract(
                          injectorContractComposer
                              .forInjectorContract(
                                  InjectorContractFixture.createDefaultInjectorContract())
                              .withInjector(injectorFixture.getWellKnownOaevImplantInjector()))
                      .withTag(tagComposer.forTag(TagFixture.getTagWithText("reference-tag")))
                      .withDocument(documentComposer.forDocument(DocumentFixture.getDocumentJpeg()))
                      .withTeam(teamComposer.forTeam(TeamFixture.getEmptyTeam())))
              .withVariable(variableComposer.forVariable(VariableFixture.getVariable()))
              .withTeam(referenceTeam())
              .withArticle(referenceArticle())
              .persist()
              .get();
      entityManager.flush();
      entityManager.clear();

      // Act
      byte[] zip =
          mvc.perform(
                  get(tenantUri(TENANT_SCENARIO_URI) + "/" + scenario.getId() + "/export")
                      .param("isWithTeams", "true")
                      .param("isWithPlayers", "true")
                      .param("isWithVariableValues", "true")
                      .accept(MediaType.APPLICATION_JSON))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsByteArray();
      String json = ZipUtils.getZipEntry(zip, SCENARIO_ENTRY, ZipUtils::streamToString);

      // Assert
      JsonReferenceFiles.assertSameOutboundJson("export/scenario-export.json", json);
    }
  }
}
