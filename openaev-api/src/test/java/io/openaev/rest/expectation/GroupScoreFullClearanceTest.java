package io.openaev.rest.expectation;

import static io.openaev.rest.expectation.ExpectationApi.EXPECTATIONS_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.ExpectationFixture.getExpectationUpdateInput;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.Group;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.utils.fixtures.AssetGroupFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectExpectationFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.AssetGroupComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectExpectationComposer;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@TestPropertySource(properties = "openaev.marking.active-tables=assets")
@WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
@DisplayName("asset group score written by a user cleared for part of the assets")
class GroupScoreFullClearanceTest extends IntegrationTest {

  private static final double FAILED = 0.0;
  private static final double SUCCESS = 100.0;

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private GroupRepository groupRepository;
  @Autowired private InjectExpectationRepository injectExpectationRepository;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectExpectationComposer injectExpectationComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AssetGroupComposer assetGroupComposer;
  @Autowired private MarkingClearanceCacheManager clearanceCache;
  @PersistenceContext private EntityManager entityManager;

  private JdbcTemplate jdbc;
  private BaseInjectExpectation greenAssetExpectation;
  private BaseInjectExpectation groupExpectation;

  @BeforeEach
  void seed() {
    jdbc = new JdbcTemplate(dataSource);
    tenantGroupComposer.reset();
    markingDefinitionComposer.reset();
    exerciseComposer.reset();
    injectComposer.reset();
    injectExpectationComposer.reset();
    endpointComposer.reset();
    assetGroupComposer.reset();

    String tenantId = Tenant.DEFAULT_TENANT_UUID;
    User user = testUserHolder.get();
    tenantRepository.addUserToTenant(user.getId(), tenantId);
    tenantMembershipCacheManager.evict(user.getId(), tenantId);

    MarkingDefinition tlpGreen = marking(MarkingDefinition.TYPE_TLP, 60, tenantId);
    MarkingDefinition tlpRed = marking(MarkingDefinition.TYPE_TLP, 70, tenantId);

    EndpointComposer.Composer green =
        endpointComposer.forEndpoint(EndpointFixture.createEndpoint("group-score-green"));
    EndpointComposer.Composer red =
        endpointComposer.forEndpoint(EndpointFixture.createEndpoint("group-score-red"));
    AssetGroupComposer.Composer group =
        assetGroupComposer
            .forAssetGroup(
                AssetGroupFixture.createAssetGroupWithAssets("group-score", new ArrayList<>()))
            .withAsset(green)
            .withAsset(red);

    greenAssetExpectation = InjectExpectationFixture.createDefaultDetectionInjectExpectation();
    BaseInjectExpectation redAssetExpectation =
        InjectExpectationFixture.createDefaultDetectionInjectExpectation();
    redAssetExpectation.setScore(FAILED);
    groupExpectation = InjectExpectationFixture.createDefaultDetectionInjectExpectation();

    InjectComposer.Composer inject =
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withEndpoint(green)
            .withEndpoint(red)
            .withAssetGroup(group)
            .withExpectation(
                injectExpectationComposer
                    .forExpectation(greenAssetExpectation)
                    .withEndpoint(green)
                    .withAssetGroup(group))
            .withExpectation(
                injectExpectationComposer
                    .forExpectation(redAssetExpectation)
                    .withEndpoint(red)
                    .withAssetGroup(group))
            .withExpectation(
                injectExpectationComposer.forExpectation(groupExpectation).withAssetGroup(group));
    exerciseComposer
        .forExercise(ExerciseFixture.createDefaultExercise())
        .withInject(inject)
        .persist();

    Group userGroup =
        tenantGroupComposer
            .forGroup(TenantGroupFixture.getGroup("group-score-" + uniqueDefinition()))
            .persist()
            .get();
    userGroup.setUsers(new ArrayList<>(List.of(user)));
    groupRepository.save(userGroup);
    entityManager.flush();

    jdbc.update(
        "UPDATE assets SET marking_ids = ? WHERE asset_id = ?",
        (Object) new String[] {tlpGreen.getId()},
        green.get().getId());
    jdbc.update(
        "UPDATE assets SET marking_ids = ? WHERE asset_id = ?",
        (Object) new String[] {tlpRed.getId()},
        red.get().getId());
    jdbc.update(
        "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?)",
        userGroup.getId(),
        tlpGreen.getId());
    clearanceCache.evictForUser(user.getId());
  }

  @Nested
  @DisplayName("when a TLP:GREEN user validates the GREEN asset")
  class GreenUserValidatesGreenAsset {

    @Test
    @DisplayName("given a failed RED asset, should store a failed group score")
    void given_failedRedAsset_should_storeFailedGroupScore() throws Exception {
      // -- Arrange --
      String greenAssetExpectationId = greenAssetExpectation.getId();
      String groupExpectationId = groupExpectation.getId();

      // -- Act --
      mvc.perform(
              put(EXPECTATIONS_URI + "/" + greenAssetExpectationId)
                  .content(asJsonString(getExpectationUpdateInput("source-id", SUCCESS)))
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());
      entityManager.flush();
      entityManager.clear();

      // -- Assert --
      Double storedGroupScore =
          jdbc.queryForObject(
              "SELECT inject_expectation_score FROM injects_expectations"
                  + " WHERE inject_expectation_id = ?",
              Double.class,
              groupExpectationId);
      assertThat(storedGroupScore).isEqualTo(FAILED);
    }
  }

  private MarkingDefinition marking(String type, int order, String tenantId) {
    return markingDefinitionComposer
        .forMarkingDefinition(createMarkingDefinition(type, uniqueDefinition(), order, "#c62828"))
        .withTenantId(tenantId)
        .persist()
        .get();
  }
}
