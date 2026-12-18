package io.openaev.utils.helpers;

import static io.openaev.rest.payload.PayloadApi.TENANT_PAYLOAD_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.CollectorType;
import io.openaev.database.model.ContractOutputElement;
import io.openaev.database.model.DetectionRemediation;
import io.openaev.database.model.OutputParser;
import io.openaev.database.model.Payload;
import io.openaev.database.model.RegexGroup;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.CollectorTypeRepository;
import io.openaev.database.repository.ContractOutputElementRepository;
import io.openaev.database.repository.DetectionRemediationRepository;
import io.openaev.database.repository.OutputParserRepository;
import io.openaev.database.repository.PayloadRepository;
import io.openaev.database.repository.RegexGroupRepository;
import io.openaev.integration.ManagerFactory;
import io.openaev.integration.impl.injectors.openaev.OpenaevInjectorIntegrationFactory;
import io.openaev.rest.payload.form.PayloadCreateInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.BuiltinConnectorRegistration;
import io.openaev.utils.fixtures.SecurityPlatformFixture;
import io.openaev.utils.fixtures.composers.SecurityPlatformComposer;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Seeds payloads with their child rows (output parser, contract output element, regex group,
 * detection remediation) in two tenants, and reads those rows back from the database.
 *
 * <p>Every read flushes and empties the session first, so it answers from the database and not from
 * an instance already loaded, and it runs in the scope of the tenant that owns the rows.
 */
@Component
@RequiredArgsConstructor
public class PayloadChildRowTestHelper {

  /** The level of a child row of a payload. */
  public enum Kind {
    PARSER,
    ELEMENT,
    GROUP,
    REMEDIATION
  }

  /** The child rows of one payload, with the tenant that owns them. */
  public record Rows(
      String tenant,
      String payload,
      String parser,
      String element,
      String group,
      String remediation) {

    public String idOf(Kind kind) {
      return switch (kind) {
        case PARSER -> parser;
        case ELEMENT -> element;
        case GROUP -> group;
        case REMEDIATION -> remediation;
      };
    }

    public String parentOf(Kind kind) {
      return switch (kind) {
        case PARSER, REMEDIATION -> payload;
        case ELEMENT -> parser;
        case GROUP -> element;
      };
    }
  }

  /**
   * A stored row. {@code value} is the field its level stores from the input: the parser mode, the
   * element rule, the group index values or the remediation text.
   */
  public record Row(String id, String parent, String value) {
    public String key() {
      return value + ":" + id;
    }
  }

  private final EntityManager entityManager;
  private final TenantScopedTransaction tenantTx;
  private final TenantIsolationTestHelper tenantHelper;
  private final BuiltinConnectorRegistration builtinConnectorRegistration;
  private final OpenaevInjectorIntegrationFactory openaevInjectorIntegrationFactory;
  private final ManagerFactory managerFactory;
  private final SecurityPlatformComposer securityPlatformComposer;
  private final PayloadRepository payloadRepository;
  private final CollectorTypeRepository collectorTypeRepository;
  private final OutputParserRepository outputParserRepository;
  private final ContractOutputElementRepository contractOutputElementRepository;
  private final RegexGroupRepository regexGroupRepository;
  private final DetectionRemediationRepository detectionRemediationRepository;

  // -- Seeding --

  /**
   * Makes the current user a member of the default tenant, with the built-in connectors, and of a
   * new tenant.
   *
   * @return the id of the new tenant
   */
  public String seedTwoTenants(String otherTenantName) throws Exception {
    securityPlatformComposer.reset();
    tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
    builtinConnectorRegistration.register(
        openaevInjectorIntegrationFactory, Tenant.DEFAULT_TENANT_UUID);
    managerFactory.getManager(Tenant.DEFAULT_TENANT_UUID).monitorIntegrations();
    return tenantHelper.createTenantWithCurrentUser(otherTenantName).getId();
  }

  public String savePlatform(String tenant) {
    return securityPlatformComposer
        .forSecurityPlatform(
            SecurityPlatformFixture.createDefault("Platform " + UUID.randomUUID(), "EDR"))
        .withTenant(new Tenant(tenant))
        .persist()
        .get()
        .getId();
  }

  /** Creates the payload in the tenant through the payload route and returns its id. */
  public String create(MockMvc mvc, String tenant, PayloadCreateInput input) throws Exception {
    String response =
        mvc.perform(
                post(TENANT_PAYLOAD_URI, tenant)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(input))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(response, "$.payload_id");
  }

  /**
   * Makes the payload one a collector owns: saving it updates it in place instead of adding a
   * version.
   */
  public void keepInPlace(String tenant, String payload) {
    Runnable markFromCollector =
        () -> {
          CollectorType type = new CollectorType("collector-" + UUID.randomUUID());
          type.setTenant(new Tenant(tenant));
          payloadRepository
              .findById(payload)
              .orElseThrow(() -> new AssertionError("payload not readable: " + payload))
              .setCollectorType(collectorTypeRepository.save(type));
        };
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      tenantTx.executeOnCurrentTransaction(
          TxCtx.forTenant(tenant),
          () -> {
            markFromCollector.run();
            return null;
          });
    } else {
      tenantTx.execute(TxCtx.forTenant(tenant), markFromCollector);
    }
  }

  /** The rows of a payload holding one row at each output level and at most one remediation. */
  public Rows rowsOf(String tenant, String payload) {
    return new Rows(
        tenant,
        payload,
        only(ids(Kind.PARSER, tenant, payload)),
        only(ids(Kind.ELEMENT, tenant, payload)),
        only(ids(Kind.GROUP, tenant, payload)),
        ids(Kind.REMEDIATION, tenant, payload).stream().findFirst().orElse(null));
  }

  public static String only(List<String> values) {
    assertThat(values).hasSize(1);
    return values.get(0);
  }

  // -- Reads --

  public <T> T read(String tenant, Supplier<T> work) {
    entityManager.flush();
    entityManager.clear();
    return tenantTx.executeOnCurrentTransaction(TxCtx.forTenant(tenant), work::get);
  }

  /** The row of the given id: empty when it is not stored. */
  public List<Row> stored(Kind kind, String tenant, String id) {
    return read(
        tenant,
        () ->
            switch (kind) {
              case PARSER -> outputParserRepository.findById(id).map(this::row).stream().toList();
              case ELEMENT ->
                  contractOutputElementRepository.findById(id).map(this::row).stream().toList();
              case GROUP -> regexGroupRepository.findById(id).map(this::row).stream().toList();
              case REMEDIATION ->
                  detectionRemediationRepository.findById(id).map(this::row).stream().toList();
            });
  }

  /** The rows of the given level held by a payload. */
  public List<Row> storedOf(Kind kind, String tenant, String payload) {
    return read(
        tenant,
        () -> {
          Payload stored =
              payloadRepository
                  .findById(payload)
                  .orElseThrow(() -> new AssertionError("payload not readable: " + payload));
          Stream<ContractOutputElement> elements =
              stored.getOutputParsers().stream()
                  .flatMap(parser -> parser.getContractOutputElements().stream());
          return switch (kind) {
            case PARSER -> stored.getOutputParsers().stream().map(this::row).toList();
            case ELEMENT -> elements.map(this::row).toList();
            case GROUP ->
                elements.flatMap(e -> e.getRegexGroups().stream()).map(this::row).toList();
            case REMEDIATION -> stored.getDetectionRemediations().stream().map(this::row).toList();
          };
        });
  }

  public List<String> parents(Kind kind, String tenant, String id) {
    return stored(kind, tenant, id).stream().map(Row::parent).toList();
  }

  public List<String> ids(Kind kind, String tenant, String payload) {
    return storedOf(kind, tenant, payload).stream().map(Row::id).toList();
  }

  /** The id held by a reference, without loading what it refers to; null for no reference. */
  private String idOf(Object reference) {
    if (reference == null) {
      return null;
    }
    return (String)
        entityManager.getEntityManagerFactory().getPersistenceUnitUtil().getIdentifier(reference);
  }

  private Row row(OutputParser parser) {
    return new Row(parser.getId(), idOf(parser.getPayload()), parser.getMode().name());
  }

  private Row row(ContractOutputElement element) {
    return new Row(element.getId(), idOf(element.getOutputParser()), element.getRule());
  }

  private Row row(RegexGroup group) {
    return new Row(group.getId(), idOf(group.getContractOutputElement()), group.getIndexValues());
  }

  private Row row(DetectionRemediation remediation) {
    return new Row(remediation.getId(), idOf(remediation.getPayload()), remediation.getValues());
  }
}
