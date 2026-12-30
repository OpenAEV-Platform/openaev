package io.openaev.api.mitigation;

import static io.openaev.api.mitigation.MitigationApi.TENANT_MITIGATION_URI;
import static io.openaev.api.mitigation.MitigationMapper.copyContent;
import static io.openaev.utils.fixtures.MitigationInputFixture.createMitigationInput;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.database.model.CollectorMitigation;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.MitigationRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RowTenantScope;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("The search of collector mitigations")
class MitigationSearchApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private MitigationRepository mitigationRepository;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private String tenant;

  @BeforeEach
  void createTenant() throws Exception {
    tenant = tenantHelper.createTenantWithCurrentUser("miti-search").getId();
  }

  private CollectorMitigation seed(String externalId) {
    CollectorMitigation mitigation = new CollectorMitigation();
    copyContent(createMitigationInput("Search " + externalId, externalId), mitigation);
    mitigation.setTenant(new Tenant(tenant));
    rowTenantScope.write(tenant, () -> mitigationRepository.save(mitigation));
    return mitigation;
  }

  private List<String> searchedIds(String direction) throws Exception {
    String body =
        """
        {"page":0,"size":50,"sorts":[{"property":"mitigation_external_id","direction":"%s"}]}
        """
            .formatted(direction);
    String response =
        mvc.perform(
                post(TENANT_MITIGATION_URI + "/search", tenant)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body)
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(response, "$.content[*].mitigation_id");
  }

  @Test
  @DisplayName("given a sort on the external id, should order the collector mitigations by it")
  void given_sortOnExternalId_should_orderByIt() throws Exception {
    // Arrange
    CollectorMitigation first = seed("M-AAA-SORT");
    CollectorMitigation second = seed("M-ZZZ-SORT");

    // Act
    List<String> ascending = searchedIds("asc");
    List<String> descending = searchedIds("desc");

    // Assert
    assertThat(ascending).contains(first.getId(), second.getId());
    assertThat(ascending.indexOf(first.getId())).isLessThan(ascending.indexOf(second.getId()));
    assertThat(descending.indexOf(second.getId())).isLessThan(descending.indexOf(first.getId()));
  }
}
