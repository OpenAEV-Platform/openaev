package io.openaev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.config.security.SecurityService;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.database.model.User;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.service.UserMappingService;
import io.openaev.service.UserService;
import io.openaev.service.user_events.UserEventService;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.env.Environment;

/** Private red test, never committed. */
@ExtendWith(MockitoExtension.class)
class SsoAccountLinkRedTest {

    @Mock private UserRepository userRepository;
    @Mock private UserService userService;
    @Mock private UserMappingService userMappingService;
    @Mock private Environment env;
    @Mock private UserEventService userEventService;
    @Mock private TenantRepository tenantRepository;
    @Mock private TenantMembershipCacheManager tenantMembershipCacheManager;
    @Mock private TenantScopedTransaction tenantScopedTransaction;

    @Test
    void sso_login_never_returns_an_unlinked_existing_account_from_the_email_alone() {
        User existing = new User();
        existing.setId(User.ADMIN_UUID);
        existing.setEmail("admin@openaev.test");
        existing.setAdmin(true);
        existing.setTenants(new ArrayList<>());
        when(userRepository.findByEmailIgnoreCase("admin@openaev.test"))
                .thenReturn(Optional.of(existing));
        lenient()
                .when(env.getProperty(anyString(), eq(String.class), anyString()))
                .thenAnswer(i -> i.getArgument(2));
        lenient()
                .when(env.getProperty(anyString(), eq(List.class), any()))
                .thenAnswer(i -> i.getArgument(2));
        lenient()
                .when(env.getProperty(anyString(), eq(Boolean.class), any()))
                .thenAnswer(i -> i.getArgument(2));
        lenient().when(tenantRepository.existsById(anyString())).thenReturn(false);
        lenient().when(userService.saveUser(any())).thenAnswer(i -> i.getArgument(0));
        lenient()
                .when(userService.createInternalUser(anyString(), any(), any(), anyString()))
                .thenAnswer(
                        i -> {
                            User u = new User();
                            u.setId("new-user");
                            u.setEmail(i.getArgument(0));
                            u.setTenants(new ArrayList<>());
                            return u;
                        });

        SecurityService service =
                new SecurityService(
                        userRepository,
                        userService,
                        userMappingService,
                        env,
                        userEventService,
                        tenantRepository,
                        tenantMembershipCacheManager,
                        tenantScopedTransaction);

        // Provider asserts the email only: no verification, no subject ever linked to this account.
        User principal =
                service.userManagement(
                        "admin@openaev.test", "any-provider", List.of(), List.of(), "Eve", "Doe");

        assertThat(principal == null ? null : principal.getId())
                .as("an SSO login must not resolve to an existing, never-linked account by its email alone")
                .isNotEqualTo(User.ADMIN_UUID);
    }
}