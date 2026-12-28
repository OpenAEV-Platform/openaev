package io.openaev.api.custom_dashboard;

import static io.openaev.database.model.TenantSettingKeys.TENANT_HOME_DASHBOARD;
import static io.openaev.database.model.TenantSettingKeys.TENANT_SCENARIO_DASHBOARD;
import static io.openaev.database.model.TenantSettingKeys.TENANT_SIMULATION_DASHBOARD;
import static io.openaev.rest.custom_dashboard.CustomDashboardApi.TENANT_CUSTOM_DASHBOARDS_URI;
import static io.openaev.rest.custom_dashboard.CustomDashboardService.STARTER_PACK_DASHBOARDS_PATTERN;
import static io.openaev.service.ImportArchiveReader.MAX_ENTRY_SIZE_KEY;
import static java.nio.charset.StandardCharsets.UTF_8;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.CustomDashboard;
import io.openaev.database.model.Setting;
import io.openaev.database.repository.CustomDashboardRepository;
import io.openaev.database.repository.SettingRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.ZipUtils;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The starter pack restore is one transaction: a file past an import limit undoes the files before
 * it. The requests run outside a test transaction, so each one commits or rolls back by itself.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@WithMockUser(isAdmin = false)
@TestPropertySource(
    properties = MAX_ENTRY_SIZE_KEY + "=" + StarterPackRestoreLimitsApiTest.MAX_ENTRY + "B")
@DisplayName("the starter pack dashboard restore with a lower archive entry size")
class StarterPackRestoreLimitsApiTest extends IntegrationTest {

  // The documents of the three dashboards of the test pack are below it.
  static final int MAX_ENTRY = 2048;
  private static final String BUNDLED_DASHBOARD = "starterpack/dashboards/default_home_v1.zip";
  private static final String DOCUMENT_ENTRY = "custom_dashboards.json";

  @Autowired private MockMvc mvc;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private CustomDashboardRepository customDashboardRepository;
  @Autowired private SettingRepository settingRepository;
  @Autowired private PackWithOneMoreDashboard pack;

  private String tenantA;

  @TestConfiguration
  static class PackConfiguration {

    @Bean
    @Primary
    PackWithOneMoreDashboard packWithOneMoreDashboard() {
      return new PackWithOneMoreDashboard();
    }
  }

  /** Lists the dashboards of the test pack, then one more file the restore reads last. */
  static class PackWithOneMoreDashboard extends PathMatchingResourcePatternResolver {

    private byte[] lastFile;

    @Override
    public Resource[] getResources(String pattern) throws IOException {
      Resource[] bundled = super.getResources(pattern);
      if (!STARTER_PACK_DASHBOARDS_PATTERN.equals(pattern)) {
        return bundled;
      }
      Resource last =
          new ByteArrayResource(lastFile) {
            @Override
            public String getFilename() {
              return "last_dashboard.zip";
            }
          };
      return Stream.concat(Stream.of(bundled), Stream.of(last)).toArray(Resource[]::new);
    }
  }

  @BeforeEach
  void createTenant() throws Exception {
    tenantA =
        tenantHelper
            .createTenantWithCapabilities("restore-limits-a", Set.of(Capability.MANAGE_DASHBOARDS))
            .getId();
  }

  @AfterEach
  void deleteTenant() {
    tenantHelper.deleteCommittedTenants(tenantA);
  }

  /** A valid dashboard named "Test 4", its document padded with spaces to the given size. */
  private static byte[] dashboardWithDocumentOf(int size) throws Exception {
    byte[] bundled = new ClassPathResource(BUNDLED_DASHBOARD).getContentAsByteArray();
    String document =
        new String(ZipUtils.extractAllFilesFromZip(bundled).get(DOCUMENT_ENTRY), UTF_8)
            .replace("Test 1", "Test 4");
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(out)) {
      zip.putNextEntry(new ZipEntry(DOCUMENT_ENTRY));
      zip.write((document + " ".repeat(size - document.length())).getBytes(UTF_8));
      zip.closeEntry();
    }
    return out.toByteArray();
  }

  private MockHttpServletResponse restore() throws Exception {
    return mvc.perform(
            post(TENANT_CUSTOM_DASHBOARDS_URI + "/starter-pack/restore", tenantA).with(csrf()))
        .andReturn()
        .getResponse();
  }

  private List<String> storedDashboards() {
    return tenantTx.execute(
        TxCtx.forTenant(tenantA),
        () ->
            StreamSupport.stream(customDashboardRepository.findAll().spliterator(), false)
                .map(CustomDashboard::getName)
                .sorted()
                .toList());
  }

  /** The names of the default home, scenario and simulation dashboards that are set. */
  private List<String> defaultDashboards() {
    return tenantTx.execute(
        TxCtx.forTenant(tenantA),
        () ->
            Stream.of(TENANT_HOME_DASHBOARD, TENANT_SCENARIO_DASHBOARD, TENANT_SIMULATION_DASHBOARD)
                .flatMap(key -> settingRepository.findByKeyAndTenantId(key.key(), tenantA).stream())
                .map(Setting::getValue)
                .filter(id -> !id.isBlank())
                .map(id -> customDashboardRepository.findById(id).orElseThrow().getName())
                .toList());
  }

  @Nested
  @DisplayName("the last file of the pack")
  class LastFile {

    @Test
    @DisplayName("past the entry size: 400, and no dashboard and no default of the files before it")
    void given_lastFilePastTheEntrySize_should_answerBadRequestAndRestoreNothing()
        throws Exception {
      // Arrange
      pack.lastFile = dashboardWithDocumentOf(MAX_ENTRY + 1);

      // Act
      MockHttpServletResponse response = restore();

      // Assert
      assertEquals(400, response.getStatus());
      assertThatJson(response.getContentAsString()).node("message").isString();
      assertAll(
          () -> assertEquals(List.of(), storedDashboards()),
          () -> assertEquals(List.of(), defaultDashboards()));
    }

    @Test
    @DisplayName("at the entry size: every dashboard is restored and the defaults are set")
    void given_lastFileAtTheEntrySize_should_restoreEveryDashboardAndTheDefaults()
        throws Exception {
      // Arrange
      pack.lastFile = dashboardWithDocumentOf(MAX_ENTRY);

      // Act
      MockHttpServletResponse response = restore();

      // Assert
      assertEquals(200, response.getStatus());
      assertEquals(List.of("Test 1", "Test 2", "Test 3", "Test 4"), storedDashboards());
      assertEquals(List.of("Test 1", "Test 2", "Test 3"), defaultDashboards());
    }
  }
}
