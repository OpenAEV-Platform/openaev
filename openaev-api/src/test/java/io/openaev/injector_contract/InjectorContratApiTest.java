package io.openaev.injector_contract;

import static io.openaev.database.model.Filters.FilterOperator.contains;
import static io.openaev.database.model.Filters.FilterOperator.eq;
import static io.openaev.database.model.Filters.FilterOperator.not_empty;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Tenant;
import io.openaev.integration.impl.injectors.challenge.ChallengeInjectorIntegrationFactory;
import io.openaev.integration.impl.injectors.channel.ChannelInjectorIntegrationFactory;
import io.openaev.integration.impl.injectors.email.EmailInjectorIntegrationFactory;
import io.openaev.integration.impl.injectors.manual.ManualInjectorIntegrationFactory;
import io.openaev.utils.fixtures.BuiltinConnectorRegistration;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.openaev.utils.pagination.SortField;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
class InjectorContratApiTest extends IntegrationTest {

  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private MockMvc mvc;
  @Autowired private EmailInjectorIntegrationFactory emailInjectorIntegrationFactory;
  @Autowired private ChallengeInjectorIntegrationFactory challengeInjectorIntegrationFactory;
  @Autowired private ChannelInjectorIntegrationFactory channelInjectorIntegrationFactory;
  @Autowired private ManualInjectorIntegrationFactory manualInjectorIntegrationFactory;
  @Autowired private InjectorContractComposer injectorContractComposer;

  @BeforeEach
  public void before() throws Exception {
    injectorContractComposer.reset();
    builtinConnectorRegistration.register(
        emailInjectorIntegrationFactory, Tenant.DEFAULT_TENANT_UUID);
    builtinConnectorRegistration.register(
        challengeInjectorIntegrationFactory, Tenant.DEFAULT_TENANT_UUID);
    builtinConnectorRegistration.register(
        channelInjectorIntegrationFactory, Tenant.DEFAULT_TENANT_UUID);
    builtinConnectorRegistration.register(
        manualInjectorIntegrationFactory, Tenant.DEFAULT_TENANT_UUID);
  }

  @Nested
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("Fetching contracts")
  class FetchingContracts {

    @Nested
    @DisplayName("Fetching a page of contracts")
    class FetchingPageOfContracts {

      @Test
      @DisplayName("Fetching first page of contracts succeed")
      void given_search_input_should_return_a_page_of_contrats() throws Exception {
        mvc.perform(
                post("/api/injector_contracts/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(PaginationFixture.getDefault().build()))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.numberOfElements").value(5));
      }

      @Test
      @DisplayName("Fetching first page of contracts failed with bad request")
      void given_a_bad_search_input_should_throw_bad_request() throws Exception {
        SearchPaginationInput searchPaginationInput =
            PaginationFixture.getDefault().size(1110).build();

        mvc.perform(
                post("/api/injector_contracts/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(searchPaginationInput))
                    .with(csrf()))
            .andExpect(status().isBadRequest());
      }
    }

    @Nested
    @DisplayName("Searching page of contracts")
    class SearchingPageOfContracts {

      @DisplayName("Fetching first page of contracts by textsearch ignoring case")
      @Test
      void given_search_input_with_textsearch_should_return_a_page_of_contrats_ignoring_case()
          throws Exception {
        SearchPaginationInput searchPaginationInput =
            PaginationFixture.getDefault().textSearch("PubLish Chal").build();

        mvc.perform(
                post("/api/injector_contracts/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(searchPaginationInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.numberOfElements").value(1));
      }

      @DisplayName("Fetching first page of contracts by textsearch with spaces")
      @Test
      void given_search_input_with_textsearch_with_spaces_should_return_a_page_of_contracts()
          throws Exception {
        SearchPaginationInput searchPaginationInput =
            PaginationFixture.getDefault().textSearch("Pu bLish Ch al").build();

        mvc.perform(
                post("/api/injector_contracts/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(searchPaginationInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.numberOfElements").value(0));
      }
    }

    @Nested
    @DisplayName("Filtering page of contracts")
    class FilteringPageOfContracts {

      @DisplayName(
          "Fetching first page of contracts by label type ignoring case and contains operator")
      @Test
      void given_search_input_with_label_type_should_return_a_page_of_contrats_ignoring_case()
          throws Exception {
        SearchPaginationInput searchPaginationInput =
            PaginationFixture.simpleSearchWithAndOperator(
                "injector_contract_labels", "multi-recipients", contains);

        mvc.perform(
                post("/api/injector_contracts/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(searchPaginationInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.numberOfElements").value(1));
      }

      @DisplayName("Fetching first page of contracts by label and equals operator")
      @Test
      void given_search_input_with_label_should_return_a_page_of_contrats() throws Exception {
        SearchPaginationInput searchPaginationInput =
            PaginationFixture.simpleSearchWithAndOperator(
                "injector_contract_labels", "Send multi-recipients mail", eq);

        mvc.perform(
                post("/api/injector_contracts/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(searchPaginationInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.numberOfElements").value(1));
      }

      @DisplayName("Fetching first page of contracts by label email ignoring case")
      @Test
      void given_search_input_with_label_should_return_a_page_of_contrats_ignoring_case()
          throws Exception {
        SearchPaginationInput searchPaginationInput =
            PaginationFixture.simpleSearchWithAndOperator(
                "injector_contract_labels", "send multi-recipients mail", eq);

        mvc.perform(
                post("/api/injector_contracts/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(searchPaginationInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.numberOfElements").value(1));
      }

      @DisplayName("Fetching only the contracts an injector is registered for")
      @Test
      void given_not_empty_injectors_filter_should_only_return_the_linked_contract()
          throws Exception {
        // Arrange
        String sharedLabel = UUID.randomUUID().toString();
        injectorContractComposer
            .forInjectorContract(
                InjectorContractFixture.createInjectorContract(
                    Map.of("en", sharedLabel + " orphan")))
            .persist();
        InjectorContract linked =
            InjectorContractFixture.createInjectorContract(Map.of("en", sharedLabel + " linked"));
        injectorContractComposer
            .forInjectorContract(linked)
            .withInjector(InjectorFixture.createDefaultPayloadInjector())
            .persist();
        SearchPaginationInput searchPaginationInput =
            PaginationFixture.simpleSearchWithAndOperator(
                "injector_contract_injectors", null, not_empty);
        searchPaginationInput.setTextSearch(sharedLabel);

        // Act + Assert
        mvc.perform(
                post("/api/injector_contracts/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(searchPaginationInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content.[0].injector_contract_id").value(linked.getId()));
      }
    }

    @Nested
    @DisplayName("Exposing the custom flag of contracts")
    class ExposingCustomFlagOfContracts {

      private void assertSearchReturnsCustomFlag(boolean custom) throws Exception {
        // Arrange
        String label = UUID.randomUUID().toString();
        InjectorContract contract =
            InjectorContractFixture.createInjectorContract(Map.of("en", label));
        contract.setCustom(custom);
        injectorContractComposer.forInjectorContract(contract).persist();
        SearchPaginationInput searchPaginationInput =
            PaginationFixture.getDefault().textSearch(label).build();

        // Act + Assert
        mvc.perform(
                post("/api/injector_contracts/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(searchPaginationInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content.[0].injector_contract_id").value(contract.getId()))
            .andExpect(jsonPath("$.content.[0].injector_contract_custom").value(custom));
      }

      @Test
      @DisplayName("A custom contract is returned with the custom flag set")
      void given_custom_contract_should_return_custom_flag_true() throws Exception {
        assertSearchReturnsCustomFlag(true);
      }

      @Test
      @DisplayName("A built-in contract is returned with the custom flag unset")
      void given_builtin_contract_should_return_custom_flag_false() throws Exception {
        assertSearchReturnsCustomFlag(false);
      }
    }

    @Nested
    @DisplayName("Sorting page of contracts")
    class SortingPageOfContracts {

      @DisplayName("Sorting by label desc")
      @Test
      void given_sort_input_should_return_a_page_of_contrats_sort_by_label_desc() throws Exception {
        SearchPaginationInput searchPaginationInput =
            PaginationFixture.getDefault()
                .textSearch("mail")
                .sorts(
                    List.of(
                        SortField.builder()
                            .property("injector_contract_labels")
                            .direction("desc")
                            .build()))
                .build();

        mvc.perform(
                post("/api/injector_contracts/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(searchPaginationInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            // "mail" is a free-text search: it only matches the two email contracts by their label
            // (the raw contract "content" path is no longer searchable, so the built-in
            // "user.email"
            // variable in every contract's content no longer makes "mail" match all of them).
            // Descending order: "Send multi-recipients mail" before "Send individual mails".
            .andExpect(jsonPath("$.numberOfElements").value(2))
            .andExpect(
                jsonPath("$.content.[0].injector_contract_labels.en")
                    .value("Send multi-recipients mail"))
            .andExpect(
                jsonPath("$.content.[1].injector_contract_labels.en")
                    .value("Send individual mails"));
      }

      @DisplayName("Sorting by label asc")
      @Test
      void given_sort_input_should_return_a_page_of_contrats_sort_by_label_asc() throws Exception {
        SearchPaginationInput searchPaginationInput =
            PaginationFixture.getDefault()
                .textSearch("mail")
                .sorts(
                    List.of(
                        SortField.builder()
                            .property("injector_contract_labels")
                            .direction("asc")
                            .build()))
                .build();

        mvc.perform(
                post("/api/injector_contracts/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(searchPaginationInput))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            // "mail" is a free-text search: it only matches the two email contracts by their label
            // (the raw contract "content" path is no longer searchable, so the built-in
            // "user.email"
            // variable in every contract's content no longer makes "mail" match all of them).
            // Ascending order: "Send individual mails" before "Send multi-recipients mail".
            .andExpect(jsonPath("$.numberOfElements").value(2))
            .andExpect(
                jsonPath("$.content.[0].injector_contract_labels.en")
                    .value("Send individual mails"))
            .andExpect(
                jsonPath("$.content.[1].injector_contract_labels.en")
                    .value("Send multi-recipients mail"));
      }
    }
  }
}
