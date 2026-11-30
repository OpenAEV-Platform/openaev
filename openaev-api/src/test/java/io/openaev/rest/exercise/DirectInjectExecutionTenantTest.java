package io.openaev.rest.exercise;

import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.context.TenantContext;
import io.openaev.database.audit.BaseEvent;
import io.openaev.rest.inject.form.DirectInjectInput;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

/**
 * The direct inject execution attributes the inject it creates to its simulation's tenant on the
 * entity itself: {@code SimulationInjectApi} attaches it with {@code InjectUtils#attachToExercise},
 * which sets the simulation's tenant on the row; an inject that names no tenant is refused by the
 * {@code NOT NULL} column. The ambient tenant of the non-prefixed route is the default one, and the
 * tenant the row carries comes from the inject. The events of the dispatch carry the tenant of the
 * simulation too, also when the request scope holds several tenants.
 */
@WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
@DisplayName("A directly executed inject carries its simulation's tenant, not the ambient one")
class DirectInjectExecutionTenantTest extends ByIdRequestScopeEnterpriseEditionTestBase {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** Collects the entity events published while a request runs. */
  static class PublishedEvents {
    final List<BaseEvent> events = new CopyOnWriteArrayList<>();

    @EventListener
    void collect(BaseEvent event) {
      events.add(event);
    }
  }

  @TestConfiguration
  static class PublishedEventsConfig {
    @Bean
    PublishedEvents publishedEvents() {
      return new PublishedEvents();
    }
  }

  @Autowired private PublishedEvents published;

  private int execute(Route route, String simulationId, String contractId) throws Exception {
    DirectInjectInput input = new DirectInjectInput();
    input.setTitle("direct inject tenant");
    input.setInjectorContract(contractId);
    input.setContent(MAPPER.createObjectNode());
    input.setUserIds(List.of());
    var request =
        multipart(route.simulation(simulationId) + "/inject")
            .file(
                new MockMultipartFile(
                    "input", "", MediaType.APPLICATION_JSON_VALUE, asJsonString(input).getBytes()))
            .file(
                new MockMultipartFile(
                    "file", "direct.txt", MediaType.TEXT_PLAIN_VALUE, new byte[0]))
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf());
    if (route.headerTenant() != null) {
      request.header(TENANT_IDS_HEADER, route.headerTenant());
    }
    TenantContext.clearCurrentTenant();
    published.events.clear();
    return mvc.perform(request).andReturn().getResponse().getStatus();
  }

  @Test
  @DisplayName("given_simulationOfTheSelectedTenant_should_writeTheInjectInItsTenant")
  void given_simulationOfTheSelectedTenant_should_writeTheInjectInItsTenant() throws Exception {
    // Arrange: the selector pins the simulation's tenant, the ambient tenant stays the default one.
    String simulationId = seedSimulation(memberTenant);
    String contractId = seedInjectorContract(memberTenant);

    // Act
    int status = execute(headerRoute(memberTenant), simulationId, contractId);

    // Assert
    assertThat(status).isEqualTo(200);
    assertThat(injectTenants(simulationId)).containsExactly(memberTenant);
  }

  @Test
  @DisplayName("given_scopeOfTwoTenants_should_publishEveryEventInTheSimulationsTenant")
  void given_scopeOfTwoTenants_should_publishEveryEventInTheSimulationsTenant() throws Exception {
    // Arrange: no selector, so the scope is the default tenant and the member tenant.
    String simulationId = seedSimulation(memberTenant);
    String contractId = seedInjectorContract(memberTenant);

    // Act
    int status = execute(noSelectorRoute(), simulationId, contractId);

    // Assert
    assertThat(status).isEqualTo(200);
    assertThat(injectTenants(simulationId)).containsExactly(memberTenant);
    assertThat(published.events).isNotEmpty();
    assertThat(published.events)
        .allSatisfy(
            event -> {
              assertThat(event.getTenantId()).isEqualTo(memberTenant);
              assertThat(event.isTenantAttributed()).isTrue();
            });
  }
}
