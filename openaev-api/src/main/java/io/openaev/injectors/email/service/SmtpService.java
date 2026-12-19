package io.openaev.injectors.email.service;

import static io.openaev.database.model.SettingKeys.SMTP_SERVICE_AVAILABLE;
import static io.openaev.database.model.SettingKeys.SMTP_SERVICE_ERROR;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.database.repository.SettingRepository;
import io.openaev.utils.base.ExternalServiceBase;
import jakarta.annotation.PostConstruct;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SmtpService extends ExternalServiceBase {

  @Value("${openaev.listener.smtp.enabled:#{true}}")
  private boolean enabled;

  private static final ServiceSettings SERVICE_SETTINGS =
      new ServiceSettings("SMTP", SMTP_SERVICE_AVAILABLE, SMTP_SERVICE_ERROR);

  private final JavaMailSender mailSender;
  private final SettingRepository settingRepository;
  private final TenantScopedTransaction tenantScopedTransaction;

  @PostConstruct
  private void init() {
    this.saveServiceOff();
  }

  public MimeMessage createMimeMessage() {
    return this.mailSender.createMimeMessage();
  }

  public void send(MimeMessage mimeMessage) {
    this.mailSender.send(mimeMessage);
  }

  // Check the connection right after startup, then every 10 seconds. It runs on the scheduler
  // thread rather than at bean creation, so an unreachable SMTP server does not delay the API.
  @Scheduled(fixedDelay = 10000, initialDelay = 0)
  public void connectionListener() {
    this.testConnection();
  }

  private void testConnection() {
    if (enabled) {
      try {
        if (mailSender instanceof JavaMailSenderImpl javaMailSender) {
          javaMailSender.testConnection();
          this.saveServiceAvailable();
        } else {
          this.saveServiceOff();
        }
      } catch (Exception e) {
        this.saveServiceFailure(e);
      }
    }
  }

  @Override
  public SettingRepository getSettingRepository() {
    return settingRepository;
  }

  @Override
  public TenantScopedTransaction getTenantScopedTransaction() {
    return tenantScopedTransaction;
  }

  @Override
  protected ServiceSettings getServiceSettings() {
    return SERVICE_SETTINGS;
  }
}
