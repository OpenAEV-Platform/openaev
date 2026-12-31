package io.openaev.processor.datapack;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Group;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.GroupRepository;
import io.openaev.utils.fixtures.MarkingDefinitionFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** Tests for the datapack protecting the "Admin" group of each tenant. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("DataPack V20261214 protected admin group")
@Transactional
@WithMockUser(isAdmin = true)
class V20261214_Protected_admin_groupTest extends IntegrationTest {

  private static final String TENANT_ID = Tenant.DEFAULT_TENANT_UUID;

  @Autowired private V20261214_Protected_admin_group dataPack;
  @Autowired private GroupRepository groupRepository;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;

  private MarkingDefinition marking;

  /** Starts from a tenant without an "Admin" group, as a tenant administrator could leave it. */
  @BeforeEach
  void removeAdminGroups() {
    markingDefinitionComposer.reset();
    entityManager
        .createNativeQuery("DELETE FROM groups WHERE tenant_id = ?1 AND group_name = ?2")
        .setParameter(1, TENANT_ID)
        .setParameter(2, PresetTenantData.ADMIN)
        .executeUpdate();
    marking =
        markingDefinitionComposer
            .forMarkingDefinition(MarkingDefinitionFixture.createDefaultMarkingDefinition())
            .withTenantId(TENANT_ID)
            .persist()
            .get();
    entityManager.flush();
    entityManager.clear();
  }

  private Group seedGroup(String name) {
    Group group = TenantGroupFixture.getGroup(name);
    group.setTenant(entityManager.getReference(Tenant.class, TENANT_ID));
    Group saved = groupRepository.save(group);
    entityManager.flush();
    return saved;
  }

  private String anyUserId() {
    return (String)
        entityManager.createNativeQuery("SELECT user_id FROM users LIMIT 1").getSingleResult();
  }

  private List<String> memberIds(String groupId) {
    @SuppressWarnings("unchecked")
    List<String> ids =
        entityManager
            .createNativeQuery("SELECT user_id FROM users_groups WHERE group_id = ?1")
            .setParameter(1, groupId)
            .getResultList();
    return ids;
  }

  private Group reload(String groupId) {
    entityManager.flush();
    entityManager.clear();
    return groupRepository.findById(groupId).orElseThrow();
  }

  @Nested
  @DisplayName("Admin group")
  class AdminGroup {

    @Test
    @DisplayName("Given the Admin group, should protect it and keep its markings and members")
    void given_adminGroup_should_protectItAndKeepItsMarkingsAndMembers() {
      // Arrange: customised by the tenant administrator
      Group admin = seedGroup(PresetTenantData.ADMIN);
      admin.setAutoNewMarking(false);
      admin.setMarkings(new HashSet<>(Set.of(marking)));
      groupRepository.save(admin);
      String userId = anyUserId();
      entityManager
          .createNativeQuery("INSERT INTO users_groups (user_id, group_id) VALUES (?1, ?2)")
          .setParameter(1, userId)
          .setParameter(2, admin.getId())
          .executeUpdate();
      entityManager.flush();

      // Act
      boolean processed = dataPack.doProcess(new Tenant(TENANT_ID));

      // Assert
      assertThat(processed).isTrue();
      Group group = reload(admin.getId());
      assertThat(group.isProtectedGroup()).isTrue();
      assertThat(group.isAutoNewMarking()).isFalse();
      assertThat(group.getMarkings())
          .extracting(MarkingDefinition::getId)
          .containsExactly(marking.getId());
      assertThat(memberIds(admin.getId())).containsExactly(userId);
    }

    @Test
    @DisplayName("Given no Admin group, should create none")
    void given_noAdminGroup_should_createNone() {
      // Act
      boolean processed = dataPack.doProcess(new Tenant(TENANT_ID));

      // Assert
      assertThat(processed).isTrue();
      entityManager.flush();
      entityManager.clear();
      assertThat(groupRepository.findByTenantIdAndName(TENANT_ID, PresetTenantData.ADMIN))
          .isEmpty();
    }
  }

  @Nested
  @DisplayName("Other groups")
  class OtherGroups {

    @Test
    @DisplayName("Given another group, should not protect it")
    void given_anotherGroup_should_notProtectIt() {
      // Arrange
      seedGroup(PresetTenantData.ADMIN);
      Group other = seedGroup("Analysts");

      // Act
      boolean processed = dataPack.doProcess(new Tenant(TENANT_ID));

      // Assert
      assertThat(processed).isTrue();
      assertThat(reload(other.getId()).isProtectedGroup()).isFalse();
    }
  }
}
