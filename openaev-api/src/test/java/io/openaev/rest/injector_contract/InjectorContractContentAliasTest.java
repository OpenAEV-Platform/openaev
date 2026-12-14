package io.openaev.rest.injector_contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.api.threat_arsenal.dto.ThreatArsenalActionWithContentOutput;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Payload;
import io.openaev.database.model.User;
import io.openaev.rest.injector_contract.InjectorContractService.OutputMode;
import io.openaev.rest.injector_contract.output.InjectorContractBaseOutput;
import io.openaev.service.UserService;
import io.openaev.utils.fixtures.InjectorContractFixture;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.Selection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaCriteriaQuery;
import org.hibernate.query.criteria.JpaPath;
import org.hibernate.query.criteria.JpaRoot;
import org.hibernate.query.criteria.JpaSelection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("InjectorContractService threat arsenal content alias")
class InjectorContractContentAliasTest {

  @Mock private EntityManager entityManager;
  @Mock private UserService userService;

  @Mock(answer = Answers.RETURNS_DEEP_STUBS)
  private HibernateCriteriaBuilder criteriaBuilder;

  @Mock(answer = Answers.RETURNS_DEEP_STUBS)
  private JpaCriteriaQuery<Tuple> criteriaQuery;

  @Mock(answer = Answers.RETURNS_DEEP_STUBS)
  private JpaCriteriaQuery<Long> countQuery;

  @Mock(answer = Answers.RETURNS_DEEP_STUBS)
  private JpaRoot<InjectorContract> injectorContractRoot;

  @Mock(answer = Answers.RETURNS_DEEP_STUBS)
  private JpaRoot<InjectorContract> countRoot;

  @Mock private JpaPath<Object> contentPath;
  @Mock private JpaSelection<Object> contentSelection;
  @Mock private TypedQuery<Tuple> typedQuery;
  @Mock private TypedQuery<Long> countTypedQuery;

  @InjectMocks private InjectorContractService injectorContractService;

  @BeforeEach
  void setUp() {
    ReflectionTestUtils.setField(injectorContractService, "entityManager", entityManager);
    when(entityManager.getCriteriaBuilder()).thenReturn(criteriaBuilder);
    when(criteriaBuilder.createTupleQuery()).thenReturn(criteriaQuery);
    when(criteriaQuery.from(InjectorContract.class)).thenReturn(injectorContractRoot);
    when(entityManager.createQuery(criteriaQuery)).thenReturn(typedQuery);

    when(criteriaBuilder.createQuery(Long.class)).thenReturn(countQuery);
    when(countQuery.from(InjectorContract.class)).thenReturn(countRoot);
    when(entityManager.createQuery(countQuery)).thenReturn(countTypedQuery);
    when(countTypedQuery.getSingleResult()).thenReturn(1L);

    User adminUser = new User();
    adminUser.setAdmin(true);
    when(userService.currentUser()).thenReturn(adminUser);
  }

  @Test
  @DisplayName(
      "given_threatArsenalContentMode_should_selectAndReadContentWithInjectorContractContentAlias")
  void
      given_threatArsenalContentMode_should_selectAndReadContentWithInjectorContractContentAlias() {
    // Arrange
    InjectorContract contract = InjectorContractFixture.createDefaultInjectorContract();
    String expectedContent = "{\"fields\":[{\"key\":\"target\",\"type\":\"text\"}]}";
    contract.setContent(expectedContent);
    contract.setLabels(Map.of("en", "Test action"));
    contract.setPlatforms(new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux});

    List<Selection<?>> selectedColumns = new ArrayList<>();
    when(criteriaQuery.multiselect(any(Selection[].class)))
        .thenAnswer(
            invocation -> {
              Selection<?>[] selections = (Selection<?>[]) invocation.getRawArguments()[0];
              selectedColumns.addAll(Arrays.asList(selections));
              return criteriaQuery;
            });

    AtomicReference<String> selectedContentAlias = new AtomicReference<>();
    when(injectorContractRoot.get(anyString()))
        .thenAnswer(
            invocation ->
                "content".equals(invocation.getArgument(0))
                    ? contentPath
                    : Answers.RETURNS_DEEP_STUBS.answer(invocation));
    when(contentPath.alias(anyString()))
        .thenAnswer(
            invocation -> {
              selectedContentAlias.set(invocation.getArgument(0));
              return contentSelection;
            });

    Tuple tuple = createThreatArsenalContentTuple(contract, selectedContentAlias);
    when(typedQuery.getResultList()).thenReturn(List.of(tuple));

    // Act
    PageImpl<? extends InjectorContractBaseOutput> page =
        injectorContractService.getSinglePage(
            Specification.unrestricted(),
            Specification.unrestricted(),
            PageRequest.of(0, 10),
            OutputMode.THREAT_ARSENAL_CONTENT,
            null,
            null,
            false);

    // Assert
    assertThat(selectedColumns).contains(contentSelection);
    assertThat(selectedContentAlias.get()).isEqualTo("injector_contract_content");
    verify(tuple).get("injector_contract_content", String.class);

    assertThat(page.getContent()).hasSize(1);
    assertThat(page.getContent().get(0)).isInstanceOf(ThreatArsenalActionWithContentOutput.class);
    ThreatArsenalActionWithContentOutput output =
        (ThreatArsenalActionWithContentOutput) page.getContent().get(0);
    assertThat(output.getId()).isEqualTo(contract.getId());
    assertThat(output.getContent()).isEqualTo(expectedContent);
  }

  private Tuple createThreatArsenalContentTuple(
      InjectorContract contract, AtomicReference<String> selectedContentAlias) {
    Map<String, Object> data = new HashMap<>();
    data.put("injector_contract_id", contract.getId());
    data.put("payload_type", "Command");
    data.put("injector_type", contract.getInjectorType());
    data.put("injector_name", "Caldera");
    data.put("injector_contract_labels", contract.getLabels());
    data.put("payload_execution_arch", Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES);
    data.put("injector_contract_platforms", contract.getPlatforms());

    Tuple tuple = mock(Tuple.class);
    when(tuple.get(anyString(), any()))
        .thenAnswer(
            invocation -> {
              String alias = invocation.getArgument(0);
              if (alias.equals(selectedContentAlias.get())) {
                return contract.getContent();
              }
              return data.get(alias);
            });
    return tuple;
  }
}
