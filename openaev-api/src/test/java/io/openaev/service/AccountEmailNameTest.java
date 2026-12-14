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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** The user's name is shown in the HTML body of account emails: it must display as written. */
@DisplayName("Account emails show the user's name as written")
class AccountEmailNameTest extends IntegrationTest {

  private static final String FIRST_NAME_WITH_HTML = "<b>Ada</b>";

  @MockitoBean private SmtpService smtpService;
  @Autowired private MockMvc mvc;
  @Autowired private UserRepository userRepository;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantMembershipCacheManager membershipCache;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @Autowired private UserService userService;

  @BeforeEach
  void setUp() {
    injectorContractFixture.getWellKnownSingleEmailContract();
    when(smtpService.createMimeMessage()).thenReturn(new MimeMessage((Session) null));
  }

  private User savedMember() {
    String email = "account-email-" + UUID.randomUUID() + "@unittests.invalid";
    User user = userRepository.save(UserFixture.getUser(FIRST_NAME_WITH_HTML, "Doe", email, false));
    tenantTx.execute(
        TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
        () -> tenantRepository.addUserToTenant(user.getId(), Tenant.DEFAULT_TENANT_UUID));
    membershipCache.evict(user.getId(), Tenant.DEFAULT_TENANT_UUID);
    return user;
  }

  private String sentHtml() throws Exception {
    ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
    verify(smtpService, timeout(20_000)).send(sent.capture());
    MimeMultipart content = (MimeMultipart) sent.getValue().getContent();
    return (String) content.getBodyPart(0).getContent();
  }

  @Nested
  @DisplayName("Password reset")
  class PasswordReset {

    @Test
    @DisplayName("A first name with HTML is escaped in the reset email")
    void given_firstNameWithHtml_should_escapeItInTheResetEmail() throws Exception {
      // Arrange
      User user = savedMember();

      // Act
      mvc.perform(
              post("/api/reset")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"login\":\"" + user.getEmail() + "\",\"lang\":\"en\"}")
                  .with(csrf()))
          .andExpect(status().isOk());

      // Assert
      String html = sentHtml();
      assertThat(html).contains("Hi &lt;b&gt;Ada&lt;/b&gt; Doe");
      assertThat(html).doesNotContain(FIRST_NAME_WITH_HTML);
    }
  }

  @Nested
  @DisplayName("Email change")
  class EmailChange {

    @Test
    @DisplayName("A first name with HTML is escaped in the change confirmation email")
    void given_firstNameWithHtml_should_escapeItInTheConfirmationEmail() throws Exception {
      // Arrange
      User user = savedMember();

      // Act: the send opens a nested scope, as when the change is confirmed in a request
      tenantTx.execute(
          TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
          () -> userService.sendEmailChangeConfirmationEmail(user));

      // Assert
      String html = sentHtml();
      assertThat(html).contains("Hi &lt;b&gt;Ada&lt;/b&gt; Doe");
      assertThat(html).doesNotContain(FIRST_NAME_WITH_HTML);
    }
  }
}
