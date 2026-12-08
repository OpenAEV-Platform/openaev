package io.openaev.service.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.context.TxCtx;
import io.openaev.database.audit.IndexEvent;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.model.Agent;
import io.openaev.database.model.AssetAgentJob;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.*;
import io.openaev.rest.asset.endpoint.form.EndpointInput;
import io.openaev.rest.asset.endpoint.form.EndpointOutput;
import io.openaev.rest.asset.endpoint.form.EndpointRegisterInput;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.service.AgentService;
import io.openaev.service.AssetService;
import io.openaev.service.EndpointService;
import io.openaev.service.account.AgentServiceAccountPrivilegeService;
import io.openaev.service.settings.RuntimeSetting;
import io.openaev.service.settings.RuntimeSettingsService;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.AssetAgentJobFixture;
import io.openaev.utils.mapper.EndpointMapper;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

@ExtendWith(MockitoExtension.class)
class EndpointServiceTest {

  private static final int MAX_SIMULTANEOUS_JOBS = 5;

  @Mock private EndpointRepository endpointRepository;
  @Mock private ExecutorRepository executorRepository;
  @Mock private AssetGroupRepository assetGroupRepository;
  @Mock private AssetAgentJobRepository assetAgentJobRepository;
  @Mock private TagRepository tagRepository;
  @Mock private AgentService agentService;
  @Mock private AssetService assetService;
  @Mock private EndpointMapper endpointMapper;
  @Mock private AgentServiceAccountPrivilegeService privilegeService;
  @Mock private ApplicationEventPublisher eventPublisher;
  @Mock private RuntimeSettingsService runtimeSettingsService;

  @InjectMocks private EndpointService endpointService;

  @BeforeEach
  void setUp() {
    org.mockito.Mockito.lenient()
        .when(runtimeSettingsService.intValue(RuntimeSetting.AGENT_MAX_SIMULTANEOUS_JOBS))
        .thenReturn(MAX_SIMULTANEOUS_JOBS);
    org.mockito.Mockito.lenient()
        .when(runtimeSettingsService.booleanValue(RuntimeSetting.AGENT_AUTO_UPDATE_ENABLED))
        .thenReturn(true);
  }

  @Nested
  class CreateEndpoint {

    @Test
    void shouldSaveEndpoint_whenGivenEntity() {
      // -------- Prepare --------
      Endpoint endpoint = new Endpoint();
      endpoint.setHostname("host1");
      when(endpointRepository.save(endpoint)).thenReturn(endpoint);

      // -------- Act --------
      Endpoint result = endpointService.createEndpoint(endpoint, Tenant.DEFAULT_TENANT_UUID);

      // -------- Assert --------
      assertNotNull(result);
      assertEquals("host1", result.getHostname());
      verify(endpointRepository).save(endpoint);
    }

    @Test
    void shouldCreateEndpointFromInput_withIpsAndMacAndTags() {
      // -------- Prepare --------
      EndpointInput input = new EndpointInput();
      input.setName("test-endpoint");
      input.setPlatform(Endpoint.PLATFORM_TYPE.Linux);
      input.setArch(Endpoint.PLATFORM_ARCH.x86_64);
      input.setHostname("host1");
      input.setIps(new String[] {"10.0.0.1"});
      input.setMacAddresses(new String[] {"AA:BB:CC:DD:EE:FF"});
      input.setTagIds(List.of("tag-1"));
      input.setEol(true);

      Tag tag = new Tag();
      tag.setId("tag-1");
      when(tagRepository.findAllByIdInTenant(List.of("tag-1"), Tenant.DEFAULT_TENANT_UUID))
          .thenReturn(List.of(tag));
      when(endpointRepository.save(any(Endpoint.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));

      // -------- Act --------
      Endpoint result = endpointService.createEndpoint(input, Tenant.DEFAULT_TENANT_UUID);

      // -------- Assert --------
      assertNotNull(result);
      assertTrue(result.isEoL());
      assertThat(result.getSeenIp()).isEqualTo("10.0.0.1");
      verify(tagRepository).findAllByIdInTenant(List.of("tag-1"), Tenant.DEFAULT_TENANT_UUID);
      verify(endpointRepository).save(any(Endpoint.class));
    }
  }

  @Nested
  @DisplayName("Creation lock (#10306)")
  class CreationLock {

    private static final String TENANT_ID = "tenant-under-test";

    private EndpointInput hostInput(String hostname) {
      EndpointInput input = new EndpointInput();
      input.setName(hostname);
      input.setHostname(hostname);
      input.setIps(new String[] {"203.0.113.7"});
      return input;
    }

    @Test
    @DisplayName("given_existingEndpoint_should_returnItWithoutTakingTheLock")
    void given_existingEndpoint_should_returnItWithoutTakingTheLock() {
      // Arrange
      EndpointInput input = hostInput("hub.example.org");
      Endpoint existing = new Endpoint();
      when(endpointRepository.findByHostnameAndAtleastOneIp(
              "hub.example.org", input.getIps(), TENANT_ID))
          .thenReturn(List.of(existing));

      // Act
      Optional<Endpoint> found = endpointService.findExistingEndpointForCreation(input, TENANT_ID);

      // Assert
      assertThat(found).containsSame(existing);
      verify(endpointRepository, never()).lockEndpointCreation(anyLong());
    }

    @Test
    @DisplayName("given_endpointCreatedConcurrently_should_findItOnceTheLockIsHeld")
    void given_endpointCreatedConcurrently_should_findItOnceTheLockIsHeld() {
      // Arrange
      EndpointInput input = hostInput("hub.example.org");
      Endpoint concurrent = new Endpoint();
      when(endpointRepository.findByHostnameAndAtleastOneIp(
              "hub.example.org", input.getIps(), TENANT_ID))
          .thenReturn(List.of(), List.of(concurrent));

      // Act
      Optional<Endpoint> found = endpointService.findExistingEndpointForCreation(input, TENANT_ID);

      // Assert
      assertThat(found).containsSame(concurrent);
      InOrder order = inOrder(endpointRepository);
      order
          .verify(endpointRepository)
          .lockEndpointCreation(EndpointService.creationLockKey(TENANT_ID, input));
      order
          .verify(endpointRepository)
          .findByHostnameAndAtleastOneIp("hub.example.org", input.getIps(), TENANT_ID);
    }

    @Test
    @DisplayName("given_unknownHost_should_answerEmptyWithTheLockHeld")
    void given_unknownHost_should_answerEmptyWithTheLockHeld() {
      // Arrange
      EndpointInput input = hostInput("new.example.org");
      when(endpointRepository.findByHostnameAndAtleastOneIp(
              "new.example.org", input.getIps(), TENANT_ID))
          .thenReturn(List.of());

      // Act
      Optional<Endpoint> found = endpointService.findExistingEndpointForCreation(input, TENANT_ID);

      // Assert
      assertThat(found).isEmpty();
      verify(endpointRepository)
          .lockEndpointCreation(EndpointService.creationLockKey(TENANT_ID, input));
    }

    @Test
    @DisplayName("given_batchWithARepeatedHost_should_lockEachHostOnceInKeyOrder")
    void given_batchWithARepeatedHost_should_lockEachHostOnceInKeyOrder() {
      // Arrange
      EndpointInput hub = hostInput("hub.example.org");
      EndpointInput www = hostInput("www.example.org");
      long hubKey = EndpointService.creationLockKey(TENANT_ID, hub);
      long wwwKey = EndpointService.creationLockKey(TENANT_ID, www);

      // Act
      endpointService.lockEndpointCreations(
          List.of(www, hub, hostInput("HUB.example.org")), TENANT_ID);

      // Assert
      InOrder order = inOrder(endpointRepository);
      order.verify(endpointRepository).lockEndpointCreation(Math.min(hubKey, wwwKey));
      order.verify(endpointRepository).lockEndpointCreation(Math.max(hubKey, wwwKey));
      verify(endpointRepository, org.mockito.Mockito.times(2)).lockEndpointCreation(anyLong());
    }

    @Test
    @DisplayName("given_sameHostInAnotherCase_should_shareTheKey")
    void given_sameHostInAnotherCase_should_shareTheKey() {
      assertThat(EndpointService.creationLockKey(TENANT_ID, hostInput("Hub.Example.org ")))
          .isEqualTo(EndpointService.creationLockKey(TENANT_ID, hostInput("hub.example.org")));
    }

    @Test
    @DisplayName("given_anotherTenantOrHost_should_useAnotherKey")
    void given_anotherTenantOrHost_should_useAnotherKey() {
      long key = EndpointService.creationLockKey(TENANT_ID, hostInput("hub.example.org"));
      assertThat(EndpointService.creationLockKey("another-tenant", hostInput("hub.example.org")))
          .isNotEqualTo(key);
      assertThat(EndpointService.creationLockKey(TENANT_ID, hostInput("www.example.org")))
          .isNotEqualTo(key);
    }

    @Test
    @DisplayName("given_anyHost_should_carryTheEndpointNamespaceInTheHighBits")
    void given_anyHost_should_carryTheEndpointNamespaceInTheHighBits() {
      assertThat(EndpointService.creationLockKey(TENANT_ID, hostInput("hub.example.org")) >>> 32)
          .isEqualTo(0x4550_0001L);
    }
  }

  @Nested
  class ReadEndpoint {

    @Test
    void shouldReturnEndpoint_whenFound() {
      // -------- Prepare --------
      Endpoint endpoint = new Endpoint();
      endpoint.setId("ep-1");
      when(endpointRepository.findByIdAndTenantId("ep-1", "tenant1"))
          .thenReturn(Optional.of(endpoint));

      // -------- Act --------
      Endpoint result = endpointService.endpoint("ep-1", "tenant1");

      // -------- Assert --------
      assertNotNull(result);
      assertEquals("ep-1", result.getId());
    }

    @Test
    void shouldThrowElementNotFoundException_whenNotFound() {
      // -------- Prepare --------
      when(endpointRepository.findByIdAndTenantId("missing", "tenant1"))
          .thenReturn(Optional.empty());

      // -------- Act / Assert --------
      assertThrows(
          ElementNotFoundException.class, () -> endpointService.endpoint("missing", "tenant1"));
    }

    @Test
    void shouldReturnAllEndpoints() {
      // -------- Prepare --------
      Endpoint ep1 = new Endpoint();
      Endpoint ep2 = new Endpoint();
      when(endpointRepository.findAll()).thenReturn(List.of(ep1, ep2));

      // -------- Act --------
      List<Endpoint> result = endpointService.endpoints();

      // -------- Assert --------
      assertEquals(2, result.size());
    }

    @Test
    void shouldReturnEndpointsByIds() {
      // -------- Prepare --------
      Endpoint ep = new Endpoint();
      ep.setId("ep-1");
      when(endpointRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class)))
          .thenReturn(List.of(ep));

      // -------- Act --------
      List<Endpoint> result = endpointService.endpoints(List.of("ep-1"));

      // -------- Assert --------
      assertEquals(1, result.size());
    }

    @Test
    void shouldFindByHostnameAndIp() {
      // -------- Prepare --------
      Endpoint ep = new Endpoint();
      String[] ips = {"10.0.0.1"};
      when(endpointRepository.findByHostnameAndAtleastOneIp(
              "host1", ips, Tenant.DEFAULT_TENANT_UUID))
          .thenReturn(List.of(ep));

      // -------- Act --------
      List<Endpoint> result =
          endpointService.findEndpointByHostnameAndAtLeastOneIp(
              "host1", ips, Tenant.DEFAULT_TENANT_UUID);

      // -------- Assert --------
      assertEquals(1, result.size());
    }

    @Test
    void shouldFindByHostnameAndMacAddress() {
      // -------- Prepare --------
      Endpoint ep = new Endpoint();
      String[] macs = {"AA:BB:CC:DD:EE:FF"};
      when(endpointRepository.findByHostnameAndAtleastOneMacAddress("host1", macs, "tenant1"))
          .thenReturn(List.of(ep));

      // -------- Act --------
      List<Endpoint> result =
          endpointService.findEndpointByHostnameAndAtLeastOneMacAddress("host1", macs, "tenant1");

      // -------- Assert --------
      assertEquals(1, result.size());
    }

    @Test
    void shouldFindByExternalReference() {
      // -------- Prepare --------
      Endpoint ep = new Endpoint();
      when(endpointRepository.findByExternalReference("ext-ref", "tenant1"))
          .thenReturn(List.of(ep));

      // -------- Act --------
      Optional<Endpoint> result =
          endpointService.findEndpointByExternalReference("ext-ref", "tenant1");

      // -------- Assert --------
      assertTrue(result.isPresent());
    }

    @Test
    void shouldFindByMacAddress() {
      // -------- Prepare --------
      Endpoint ep = new Endpoint();
      String[] macs = {"AA:BB:CC:DD:EE:FF"};
      when(endpointRepository.findByAtleastOneMacAddress(macs, "tenant1")).thenReturn(List.of(ep));

      // -------- Act --------
      Optional<Endpoint> result =
          endpointService.findEndpointByAtLeastOneMacAddress(macs, "tenant1");

      // -------- Assert --------
      assertTrue(result.isPresent());
    }

    @Test
    void shouldReturnEmptyOptional_whenNoMacAddressMatch() {
      // -------- Prepare --------
      String[] macs = {"00:00:00:00:00:00"};
      when(endpointRepository.findByAtleastOneMacAddress(macs, "tenant1"))
          .thenReturn(Collections.emptyList());

      // -------- Act --------
      Optional<Endpoint> result =
          endpointService.findEndpointByAtLeastOneMacAddress(macs, "tenant1");

      // -------- Assert --------
      assertTrue(result.isEmpty());
    }
  }

  @Nested
  @DisplayName("Tenant Isolation")
  class TenantIsolation {

    @Test
    @DisplayName("Endpoint lookup should use current tenant and return endpoint from same tenant")
    void given_endpointInTenantX_should_beReadableFromTenantX() {
      // -------- Prepare --------
      Endpoint endpoint = new Endpoint();
      endpoint.setId("ep-tenant-x");
      when(endpointRepository.findByIdAndTenantId("ep-tenant-x", "tenant-x"))
          .thenReturn(Optional.of(endpoint));

      // -------- Act --------
      Endpoint result = endpointService.endpoint("ep-tenant-x", "tenant-x");

      // -------- Assert --------
      assertNotNull(result);
      assertEquals("ep-tenant-x", result.getId());
      verify(endpointRepository).findByIdAndTenantId("ep-tenant-x", "tenant-x");
    }

    @Test
    @DisplayName("Endpoint lookup should NOT return endpoint from another tenant")
    void given_endpointInTenantX_should_notBeReadableFromTenantY() {
      // -------- Prepare --------
      when(endpointRepository.findByIdAndTenantId("ep-tenant-x", "tenant-y"))
          .thenReturn(Optional.empty());

      // -------- Act / Assert --------
      assertThrows(
          ElementNotFoundException.class,
          () -> endpointService.endpoint("ep-tenant-x", "tenant-y"));
      verify(endpointRepository).findByIdAndTenantId("ep-tenant-x", "tenant-y");
    }

    @Test
    @DisplayName("Hostname and IP lookup with explicit tenant should use provided tenant")
    void given_hostnameAndIpLookup_should_useProvidedTenant() {
      // -------- Prepare --------
      String[] ips = {"10.0.0.1"};
      when(endpointRepository.findByHostnameAndAtleastOneIp("host-x", ips, "tenant-x"))
          .thenReturn(List.of(new Endpoint()));

      // -------- Act --------
      List<Endpoint> result =
          endpointService.findEndpointByHostnameAndAtLeastOneIp("host-x", ips, "tenant-x");

      // -------- Assert --------
      assertThat(result).hasSize(1);
      verify(endpointRepository).findByHostnameAndAtleastOneIp("host-x", ips, "tenant-x");
    }

    @Test
    @DisplayName("Hostname and IP lookup with explicit tenant should use provided tenant")
    void given_hostnameAndIpLookupWithTenantArgument_should_useProvidedTenant() {
      // -------- Prepare --------
      String[] ips = {"10.0.0.2"};
      when(endpointRepository.findByHostnameAndAtleastOneIp("host-explicit", ips, "tenant-z"))
          .thenReturn(List.of(new Endpoint()));

      // -------- Act --------
      List<Endpoint> result =
          endpointService.findEndpointByHostnameAndAtLeastOneIp("host-explicit", ips, "tenant-z");

      // -------- Assert --------
      assertThat(result).hasSize(1);
      verify(endpointRepository).findByHostnameAndAtleastOneIp("host-explicit", ips, "tenant-z");
    }
  }

  @Nested
  @DisplayName("getEndpointJobs")
  class GetEndpointJobs {

    @Test
    void given_serviceModeInput_should_returnMatchingJobs() {
      // Arrange
      Agent agent = AgentFixture.createDefaultAgentService();
      AssetAgentJob job = AssetAgentJobFixture.createDefaultAssetAgentJob(agent);

      EndpointRegisterInput input = new EndpointRegisterInput();
      input.setExternalReference("ref-001");
      input.setService(true);
      input.setElevated(true);
      input.setExecutedByUser(Agent.ADMIN_SYSTEM_WINDOWS);

      when(assetAgentJobRepository.findAll(any(Specification.class), any(Pageable.class)))
          .thenReturn(new PageImpl<>(List.of(job)));

      // Act
      List<AssetAgentJob> result = endpointService.getEndpointJobs(input);

      // Assert
      assertThat(result).containsExactly(job);
    }

    @Test
    void given_noMatchingJobs_should_returnEmptyList() {
      // Arrange
      EndpointRegisterInput input = new EndpointRegisterInput();
      input.setExternalReference("ref-unknown");
      input.setService(true);
      input.setElevated(true);
      input.setExecutedByUser(Agent.ADMIN_SYSTEM_WINDOWS);

      when(assetAgentJobRepository.findAll(any(Specification.class), any(Pageable.class)))
          .thenReturn(new PageImpl<>(List.of()));

      // Act
      List<AssetAgentJob> result = endpointService.getEndpointJobs(input);

      // Assert
      assertThat(result).isEmpty();
    }
  }

  @Nested
  class UpdateEndpoint {

    @Test
    void shouldUpdateEndpointAndSetTimestamp() {
      // -------- Prepare --------
      Endpoint endpoint = new Endpoint();
      endpoint.setId("ep-1");
      when(endpointRepository.save(any(Endpoint.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));

      // -------- Act --------
      Endpoint result = endpointService.updateEndpoint(endpoint);

      // -------- Assert --------
      assertNotNull(result.getUpdatedAt());
      verify(endpointRepository).save(endpoint);
    }

    @Test
    void shouldBuildUpdatedEndpointFromInput() {
      // -------- Prepare --------
      Endpoint existing = new Endpoint();
      existing.setId("ep-1");
      existing.setTenant(new Tenant("tenant1"));
      when(endpointRepository.findByIdAndTenantIdIn("ep-1", Set.of("tenant1")))
          .thenReturn(Optional.of(existing));

      EndpointInput input = new EndpointInput();
      input.setName("updated-endpoint");
      input.setPlatform(Endpoint.PLATFORM_TYPE.Linux);
      input.setArch(Endpoint.PLATFORM_ARCH.x86_64);
      input.setHostname("host-updated");
      input.setIps(new String[] {"10.0.0.1"});
      input.setEol(false);
      input.setTagIds(List.of());
      when(tagRepository.findAllByIdInTenant(List.of(), "tenant1"))
          .thenReturn(Collections.emptyList());

      // -------- Act --------
      Endpoint result =
          endpointService.buildUpdatedEndpoint(TxCtx.forTenant("tenant1"), "ep-1", input);

      // -------- Assert --------
      assertNotNull(result);
      assertFalse(result.isEoL());
      assertThat(result.getSeenIp()).isEqualTo("10.0.0.1");
    }
  }

  @Nested
  @DisplayName("Endpoint of the request scope")
  class EndpointInScope {

    @Test
    @DisplayName("given a scope of two tenants should look the endpoint up in those tenants")
    void given_scopeOfTwoTenants_should_lookTheEndpointUpInThoseTenants() {
      // Arrange
      Endpoint existing = new Endpoint();
      existing.setId("ep-1");
      when(endpointRepository.findByIdAndTenantIdIn("ep-1", Set.of("tenant-a", "tenant-b")))
          .thenReturn(Optional.of(existing));

      // Act
      Endpoint result =
          endpointService.endpointInScope(TxCtx.forTenants(Set.of("tenant-a", "tenant-b")), "ep-1");

      // Assert
      assertThat(result).isSameAs(existing);
    }

    @Test
    @DisplayName("given an endpoint outside the scope should answer not found")
    void given_endpointOutsideTheScope_should_answerNotFound() {
      // Arrange
      when(endpointRepository.findByIdAndTenantIdIn("ep-1", Set.of("tenant-a")))
          .thenReturn(Optional.empty());

      // Act & Assert
      assertThrows(
          ElementNotFoundException.class,
          () -> endpointService.endpointInScope(TxCtx.forTenant("tenant-a"), "ep-1"));
    }
  }

  @Nested
  @DisplayName("deleteEndpoint")
  class DeleteEndpoint {

    @Test
    @DisplayName("given a delete that removed a row, should publish the index delete event")
    void given_deletedRow_should_publishIndexDeleteEvent() {
      // Arrange
      when(endpointRepository.deleteEndpointById("ep-1")).thenReturn(1);

      // Act
      endpointService.deleteEndpoint("ep-1");

      // Assert
      ArgumentCaptor<IndexEvent> event = ArgumentCaptor.forClass(IndexEvent.class);
      verify(eventPublisher).publishEvent(event.capture());
      assertThat(event.getValue().getType()).isEqualTo(ModelBaseListener.DATA_DELETE);
      assertThat(event.getValue().getId()).isEqualTo("ep-1");
    }

    @Test
    @DisplayName("given a delete that matched no row, should throw not found and publish nothing")
    void given_noRowMatched_should_throwNotFoundAndPublishNothing() {
      // Arrange
      when(endpointRepository.deleteEndpointById("ep-1")).thenReturn(0);

      // Act & Assert
      assertThrows(ElementNotFoundException.class, () -> endpointService.deleteEndpoint("ep-1"));
      verify(eventPublisher, never()).publishEvent(any(Object.class));
    }
  }

  @Nested
  class InstallationDirectory {

    @Test
    void shouldReturnWindowsServiceDir_whenPlatformIsWindows() {
      String result = endpointService.generateInstallationDir("Windows", "service", null);
      assertEquals(EndpointService.OPENAEV_INSTALL_DIR_WINDOWS_SERVICE, result);
    }

    @Test
    void shouldReturnWindowsServiceUserDir_whenModeIsServiceUser() {
      String result = endpointService.generateInstallationDir("Windows", "service-user", null);
      assertEquals(EndpointService.OPENAEV_INSTALL_DIR_WINDOWS_SERVICE_USER, result);
    }

    @Test
    void shouldReturnWindowsSessionUserDir_whenModeIsSessionUser() {
      String result = endpointService.generateInstallationDir("Windows", "session-user", null);
      assertEquals(EndpointService.OPENAEV_INSTALL_DIR_WINDOWS_SESSION_USER, result);
    }

    @Test
    void shouldReturnUnixServiceDir_whenPlatformIsLinux() {
      String result = endpointService.generateInstallationDir("Linux", "service", null);
      assertEquals(EndpointService.OPENAEV_INSTALL_DIR_UNIX_SERVICE, result);
    }

    @Test
    void shouldReturnUnixServiceUserDir() {
      String result = endpointService.generateInstallationDir("Linux", "service-user", null);
      assertEquals(EndpointService.OPENAEV_INSTALL_DIR_UNIX_SERVICE_USER, result);
    }

    @Test
    void shouldReturnUnixSessionUserDir() {
      String result = endpointService.generateInstallationDir("Linux", "session-user", null);
      assertEquals(EndpointService.OPENAEV_INSTALL_DIR_UNIX_SESSION_USER, result);
    }

    @Test
    void shouldReturnCustomDir_whenProvided() {
      String result =
          endpointService.generateInstallationDir("Linux", "service", "/custom/openaev-dir");
      assertEquals("/custom/openaev-dir", result);
    }

    @Test
    void shouldRejectUnsafeDir_whenProvided() {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              endpointService.generateInstallationDir(
                  "Linux", "service", "/opt/openaev\"; echo unsafe; #"));
      assertThrows(
          IllegalArgumentException.class,
          () -> endpointService.generateInstallationDir("Windows", "service", "C:\\OAEV\\"));
    }

    @Test
    void shouldFallBackToDefault_whenDirIsNullOrEmpty() {
      assertEquals(
          EndpointService.OPENAEV_INSTALL_DIR_UNIX_SERVICE,
          endpointService.generateInstallationDir("Linux", "service", null));
      assertEquals(
          EndpointService.OPENAEV_INSTALL_DIR_UNIX_SERVICE,
          endpointService.generateInstallationDir("Linux", "service", ""));
    }

    @Test
    void shouldNotValidateServerDefaults() {
      // the Windows session-user default is expanded by PowerShell on purpose, so it contains a $
      assertEquals(
          EndpointService.OPENAEV_INSTALL_DIR_WINDOWS_SESSION_USER,
          endpointService.generateInstallationDir("Windows", "session-user", null));
    }
  }

  @Nested
  class ServiceName {

    @Test
    void shouldReturnWindowsServiceName_whenPlatformIsWindows() {
      String result = endpointService.generateServiceNameOrPrefix("Windows", "service", null);
      assertEquals(EndpointService.OPENAEV_SERVICE_NAME_WINDOWS_SERVICE, result);
    }

    @Test
    void shouldReturnWindowsServiceUserName() {
      String result = endpointService.generateServiceNameOrPrefix("Windows", "service-user", null);
      assertEquals(EndpointService.OPENAEV_SERVICE_NAME_WINDOWS_SERVICE_USER, result);
    }

    @Test
    void shouldReturnWindowsSessionUserName() {
      String result = endpointService.generateServiceNameOrPrefix("Windows", "session-user", null);
      assertEquals(EndpointService.OPENAEV_SERVICE_NAME_WINDOWS_SESSION_USER, result);
    }

    @Test
    void shouldReturnUnixServiceName() {
      String result = endpointService.generateServiceNameOrPrefix("Linux", "service", null);
      assertEquals(EndpointService.OPENAEV_SERVICE_NAME_UNIX_SERVICE, result);
    }

    @Test
    void shouldReturnUnixSessionUserName() {
      String result = endpointService.generateServiceNameOrPrefix("Linux", "session-user", null);
      assertEquals(EndpointService.OPENAEV_SERVICE_NAME_UNIX_SESSION_USER, result);
    }

    @Test
    void shouldReturnCustomName_whenProvided() {
      String result =
          endpointService.generateServiceNameOrPrefix("Windows", "service", "openaev-my-service");
      assertEquals("openaev-my-service", result);
    }

    @Test
    void shouldRejectUnsafeName_whenProvided() {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              endpointService.generateServiceNameOrPrefix(
                  "Linux", "service", "openaev\"; echo unsafe; #"));
      assertThrows(
          IllegalArgumentException.class,
          () -> endpointService.generateServiceNameOrPrefix("Linux", "service", "sshd"));
    }
  }

  @Nested
  class ScenarioAndSimulationEndpoints {

    @Test
    void shouldReturnEndpointsForScenario() {
      // -------- Prepare --------
      Endpoint ep = new Endpoint();
      when(endpointRepository.findDistinctByInjectsScenarioId("sc-1")).thenReturn(List.of(ep));

      // -------- Act --------
      List<Endpoint> result = endpointService.endpointsForScenario("sc-1");

      // -------- Assert --------
      assertEquals(1, result.size());
    }

    @Test
    void shouldReturnEndpointsForSimulation() {
      // -------- Prepare --------
      Endpoint ep = new Endpoint();
      when(endpointRepository.findDistinctByInjectsExerciseId("sim-1")).thenReturn(List.of(ep));

      // -------- Act --------
      List<Endpoint> result = endpointService.endpointsForSimulation("sim-1");

      // -------- Assert --------
      assertEquals(1, result.size());
    }

    @Test
    void shouldReturnEndpointOutputsForScenario() {
      // -------- Prepare --------
      Endpoint ep = new Endpoint();
      EndpointOutput output = EndpointOutput.builder().id("ep-1").build();
      when(endpointRepository.findDistinctByInjectsScenarioIdAndIdIn("sc-1", List.of("ep-1")))
          .thenReturn(List.of(ep));
      when(endpointMapper.toEndpointOutput(ep)).thenReturn(output);

      // -------- Act --------
      List<EndpointOutput> result =
          endpointService.endpointsByIdsForScenario("sc-1", List.of("ep-1"));

      // -------- Assert --------
      assertEquals(1, result.size());
      assertEquals("ep-1", result.getFirst().getId());
    }

    @Test
    void shouldReturnEndpointOutputsForSimulation() {
      // -------- Prepare --------
      Endpoint ep = new Endpoint();
      EndpointOutput output = EndpointOutput.builder().id("ep-2").build();
      when(endpointRepository.findDistinctByInjectsExerciseIdAndIdIn("sim-1", List.of("ep-2")))
          .thenReturn(List.of(ep));
      when(endpointMapper.toEndpointOutput(ep)).thenReturn(output);

      // -------- Act --------
      List<EndpointOutput> result =
          endpointService.endpointsByIdsForSimulation("sim-1", List.of("ep-2"));

      // -------- Assert --------
      assertEquals(1, result.size());
      assertEquals("ep-2", result.getFirst().getId());
    }
  }
}
