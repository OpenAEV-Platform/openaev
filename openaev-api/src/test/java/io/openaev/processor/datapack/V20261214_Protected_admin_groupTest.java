package io.openaev.processor.datapack;

import static io.openaev.service.account.AbstractPrivilegeService.getUUIDFromName;
import static io.openaev.service.account.AdminPrivilegeService.ADMIN_ACCESS;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Role;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.GroupRepository;
import io.openaev.service.TenantRoleService;
import io.openaev.utils.fixtures.MarkingDefinitionFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** Tests for the datapack protecting, or restoring, the administrators group of each tenant. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("DataPack V20261214 protected admin group")
@Transactional
@WithMockUser(isAdmin = true)
class V20261214_Protected_admin_groupTest extends IntegrationTest {

  private static final String TENANT_ID = Tenant.DEFAULT_TENANT_UUID;

  @Autowired private V20261214_Protected_admin_group dataPack;
  @Autowired private GroupRepository groupRepository;
  @Autowired private TenantRoleService tenantRoleService;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;

  private MarkingDefinition marking;

  /** Removes every administrators group of the tenant, as a tenant administrator could have. */
  @BeforeEach
  void removeAdminGroups() {
    markingDefinitionComposer.reset();
    entityManager
        .createNativeQuery(
            "DELETE FROM groups WHERE tenant_id = ?1 AND (group_name = ?2 OR group_id = ?3"
                + " OR group_protected OR group_id IN (SELECT gr.group_id FROM groups_roles gr"
                + " JOIN roles_capabilities rc ON rc.role_id = gr.role_id"
                + " WHERE rc.capability = 'BYPASS'))")
        .setParameter(1, TENANT_ID)
        .setParameter(2, PresetTenantData.ADMIN)
        .setParameter(3, getUUIDFromName(ADMIN_ACCESS.groupId(), TENANT_ID))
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

  private List<Group> adminGroups() {
    entityManager.flush();
    entityManager.clear();
    return groupRepository.findByTenantIdAndName(TENANT_ID, PresetTenantData.ADMIN);
  }

  private Group seedAdminGroup(Set<Capability> roleCapabilities) {
    return seedGroup(PresetTenantData.ADMIN, roleCapabilities);
  }

  private Group seedGroup(String name, Set<Capability> roleCapabilities) {
    Role role =
        tenantRoleService.createRoleInternal(
            UUID.randomUUID().toString(),
            PresetTenantData.ADMIN,
            PresetTenantData.ADMIN,
            roleCapabilities,
            TENANT_ID);
    Group group = TenantGroupFixture.getGroup(name);
    group.setTenant(entityManager.getReference(Tenant.class, TENANT_ID));
    group.setRoles(List.of(role));
    Group saved = groupRepository.save(group);
    entityManager.flush();
    return saved;
  }

  @Nested
  @DisplayName("Restore")
  class Restore {

    @Test
    @DisplayName("Given a deleted admin group, should recreate it protected with every marking")
    void given_deletedAdminGroup_should_recreateItProtectedWithEveryMarking() {
      // Act
      boolean processed = dataPack.doProcess(new Tenant(TENANT_ID));

      // Assert
      assertThat(processed).isTrue();
      List<Group> groups = adminGroups();
      assertThat(groups).hasSize(1);
      Group group = groups.getFirst();
      assertThat(group.isProtectedGroup()).isTrue();
      assertThat(group.isAutoNewMarking()).isTrue();
      assertThat(group.getMarkings())
          .extracting(MarkingDefinition::getId)
          .contains(marking.getId());
      assertThat(group.getRoles()).anyMatch(Role::hasBypass);
      assertThat(group.getUsers()).isEmpty();
    }
  }

  @Nested
  @DisplayName("Adopt")
  class Adopt {

    @Test
    @DisplayName("Given an admin group holding BYPASS, should protect it without a duplicate")
    void given_adminGroupWithBypass_should_protectItWithoutDuplicate() {
      // Arrange
      Group existing = seedAdminGroup(Set.of(Capability.BYPASS));

      // Act
      boolean processed = dataPack.doProcess(new Tenant(TENANT_ID));

      // Assert
      assertThat(processed).isTrue();
      List<Group> groups = adminGroups();
      assertThat(groups).extracting(Group::getId).containsExactly(existing.getId());
      assertThat(groups.getFirst().isProtectedGroup()).isTrue();
    }

    @Test
    @DisplayName("Given a renamed seeded admin group, should protect it without creating another")
    void given_renamedSeededAdminGroup_should_protectItWithoutCreatingAnother() {
      // Arrange: seeded with a random id, then renamed by the tenant administrator
      Group renamed = seedGroup("Tenant administrators", Set.of(Capability.BYPASS));

      // Act
      boolean processed = dataPack.doProcess(new Tenant(TENANT_ID));

      // Assert
      assertThat(processed).isTrue();
      assertThat(adminGroups()).isEmpty();
      Group group = groupRepository.findById(renamed.getId()).orElseThrow();
      assertThat(group.isProtectedGroup()).isTrue();
      assertThat(group.getName()).isEqualTo("Tenant administrators");
    }

    @Test
    @DisplayName("Given an adopted group with customised markings, should keep them")
    void given_adoptedGroupWithCustomisedMarkings_should_keepThem() {
      // Arrange: the tenant administrator revoked the markings and the automatic assignment
      Group existing = seedAdminGroup(Set.of(Capability.BYPASS));
      existing.setAutoNewMarking(false);
      existing.setMarkings(new HashSet<>());
      groupRepository.save(existing);

      // Act
      boolean processed = dataPack.doProcess(new Tenant(TENANT_ID));

      // Assert
      assertThat(processed).isTrue();
      Group group = adminGroups().getFirst();
      assertThat(group.getId()).isEqualTo(existing.getId());
      assertThat(group.isProtectedGroup()).isTrue();
      assertThat(group.isAutoNewMarking()).isFalse();
      assertThat(group.getMarkings()).extracting(MarkingDefinition::getId).isEmpty();
    }

    @Test
    @DisplayName("Given a group named Admin without BYPASS, should leave it and create another")
    void given_adminGroupWithoutBypass_should_leaveItAndCreateAProtectedOne() {
      // Arrange
      Group withoutBypass = seedAdminGroup(Set.of(Capability.ACCESS_ASSESSMENT));

      // Act
      boolean processed = dataPack.doProcess(new Tenant(TENANT_ID));

      // Assert
      assertThat(processed).isTrue();
      List<Group> groups = adminGroups();
      assertThat(groups).hasSize(2);
      assertThat(groups)
          .filteredOn(group -> group.getId().equals(withoutBypass.getId()))
          .singleElement()
          .satisfies(group -> assertThat(group.isProtectedGroup()).isFalse());
      assertThat(groups)
          .filteredOn(group -> !group.getId().equals(withoutBypass.getId()))
          .singleElement()
          .satisfies(group -> assertThat(group.isProtectedGroup()).isTrue());
    }
  }
}
