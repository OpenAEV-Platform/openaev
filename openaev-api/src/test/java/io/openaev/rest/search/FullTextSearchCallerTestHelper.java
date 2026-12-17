package io.openaev.rest.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.TestUserHolder;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Turns the current user, a member of tenant A with the users capability there, into one kind of
 * caller of the full text search, and checks it is that kind.
 */
@Component
@RequiredArgsConstructor
public class FullTextSearchCallerTestHelper {

  /** The caller, always a member of A with the users capability there. */
  enum Caller {
    MEMBER_OF_A,
    MEMBER_OF_A_AND_B,
    PLATFORM_ADMINISTRATOR,
    PLATFORM_BYPASS
  }

  private final EntityManager entityManager;
  private final UserRepository userRepository;
  private final TestUserHolder testUserHolder;
  private final TenantIsolationTestHelper tenantHelper;
  private final PlatformGroupComposer platformGroupComposer;
  private final PlatformRoleComposer platformRoleComposer;
  private final FullTextSearchUserTestHelper helper;

  void reset() {
    platformGroupComposer.reset();
    platformRoleComposer.reset();
  }

  /** Makes the current user a {@code caller}, then checks the admin flag, BYPASS and tenants. */
  void becomeCaller(Caller caller, String tenantA, String tenantB) {
    User current = testUserHolder.get();
    switch (caller) {
      case MEMBER_OF_A -> {}
      case MEMBER_OF_A_AND_B -> tenantHelper.attachCurrentUserToTenant(tenantB);
      case PLATFORM_ADMINISTRATOR -> grantAdministrator(current);
      case PLATFORM_BYPASS -> grantPlatformBypass(current);
    }
    entityManager.flush();
    entityManager.clear();

    User stored = userRepository.findById(current.getId()).orElseThrow();
    assertThat(stored.isAdmin()).isEqualTo(caller == Caller.PLATFORM_ADMINISTRATOR);
    assertThat(stored.hasPlatformBypass()).isEqualTo(caller == Caller.PLATFORM_BYPASS);
    assertThat(helper.isMember(current, tenantA)).isTrue();
    assertThat(helper.isMember(current, tenantB)).isEqualTo(caller == Caller.MEMBER_OF_A_AND_B);
  }

  private void grantAdministrator(User user) {
    User stored = userRepository.findById(user.getId()).orElseThrow();
    stored.setAdmin(true);
    userRepository.save(stored);
  }

  private void grantPlatformBypass(User user) {
    Group group = PlatformGroupFixture.getPlatformGroup("scope-" + UUID.randomUUID());
    group.setUsers(List.of(user));
    platformGroupComposer
        .forPlatformGroup(group)
        .withRole(
            platformRoleComposer.forPlatformRole(
                PlatformRoleFixture.getPlatformRole(
                    "scope-" + UUID.randomUUID(), Set.of(Capability.BYPASS))))
        .persist();
  }
}
