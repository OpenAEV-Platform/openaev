package io.openaev.integration.impl.secret;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

import io.openaev.integration.impl.secrets.local.LocalSecretsProviderIntegrationFactory;
import io.openaev.service.FileService;
import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("LocalSecretsProviderIntegrationFactory")
class LocalSecretsProviderIntegrationFactoryTest {

  private static final String TENANT_ID = "tenant-id";

  @Mock private FileService fileService;
  @InjectMocks private LocalSecretsProviderIntegrationFactory factory;

  @Nested
  @DisplayName("Tenant registration")
  class TenantRegistration {

    @Test
    @DisplayName("given an unreachable storage should register the tenant without failing")
    void given_unreachableStorage_should_registerWithoutFailing() throws Exception {
      // Arrange
      doThrow(new IOException("unexpected end of stream"))
          .when(fileService)
          .uploadStream(anyString(), anyString(), anyString(), any(InputStream.class));

      // Act and assert
      assertThatCode(() -> factory.registerForTenant(TENANT_ID)).doesNotThrowAnyException();
      verify(fileService)
          .uploadStream(
              eq(TENANT_ID),
              eq(FileService.SECRETS_PROVIDERS_IMAGES_ICONS_BASE_PATH),
              anyString(),
              any(InputStream.class));
    }
  }
}
