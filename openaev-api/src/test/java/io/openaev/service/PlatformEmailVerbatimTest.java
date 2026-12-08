package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.config.cache.TenantMembershipCacheManager;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.injectors.email.service.SmtpService;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.UserFixture;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Platform emails (password reset, email change, notifications) are composed in full by the
 * platform before they reach the email injector, so they must be delivered exactly as composed.
 */
@DisplayName("Platform emails are delivered as composed")
class PlatformEmailVerbatimTest extends IntegrationTest {

  @MockitoBean private SmtpService smtpService;
  @Autowired private MockMvc mvc;
  @Autowired private UserRepository userRepository;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantMembershipCacheManager membershipCache;
  @Autowired private InjectorContractFixture injectorContractFixture;

  @Nested
  @DisplayName("Password reset")
  class PasswordReset {

    @Test
    @DisplayName("A first name containing braces reaches the email unchanged")
    void given_firstNameWithBraces_should_deliverItUnchanged() throws Exception {
      // Arrange
      injectorContractFixture.getWellKnownSingleEmailContract();
      String email = "verbatim-" + UUID.randomUUID() + "@unittests.invalid";
      User user =
          userRepository.save(UserFixture.getUser("Ada ${user.email}", "Doe", email, false));
      tenantTx.execute(
          TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
          () -> tenantRepository.addUserToTenant(user.getId(), Tenant.DEFAULT_TENANT_UUID));
      membershipCache.evict(user.getId(), Tenant.DEFAULT_TENANT_UUID);
      when(smtpService.createMimeMessage()).thenReturn(new MimeMessage((Session) null));

      // Act
      mvc.perform(
              post("/api/reset")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"login\":\"" + email + "\",\"lang\":\"en\"}")
                  .with(csrf()))
          .andExpect(status().isOk());

      // Assert
      ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
      verify(smtpService, timeout(20_000)).send(sent.capture());
      MimeMultipart content = (MimeMultipart) sent.getValue().getContent();
      String html = (String) content.getBodyPart(0).getContent();
      assertThat(html).contains("Hi Ada ${user.email} Doe");
    }
  }
}
