package io.openaev.processor.datapack;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.context.TxCtx;
import io.openaev.database.model.AssetGroup;
import io.openaev.database.model.Filters;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Payload;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.AssetGroupRepository;
import io.openaev.rest.inject.form.InjectInput;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.payload.service.PayloadService;
import io.openaev.rest.scenario.form.ScenarioInput;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.AssetGroupService;
import io.openaev.service.DataPackService;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.scenario.ScenarioService;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Seeds the "OTP Thief" ATT&CK Mobile demo scenario on top of the mobile payloads of {@code
 * V20261203}: an ordered kill chain targeting a dynamic "Android" asset group (any enrolled Android
 * endpoint), so it needs no endpoint at boot. Gated by ANDROID_AGENT; idempotent through the
 * scenario external reference. Runs after the payloads it chains.
 */
@Component
@Slf4j
public class V20261204_Mobile_scenario extends DataPack {

  private static final String SCENARIO_REF = "oaev-mobile-otp-thief";
  private static final String GROUP_REF = "oaev-android-endpoints";

  private record Step(String payloadExternalId, long offsetSeconds) {}

  private static final List<Step> CHAIN =
      List.of(
          new Step("oaev-android-t1633", 0),
          new Step("oaev-android-t1426", 30),
          new Step("oaev-android-t1418", 60),
          new Step("oaev-android-t1417", 90),
          new Step("oaev-android-t1517", 120),
          new Step("oaev-android-contacts", 150),
          new Step("oaev-android-sms", 180),
          new Step("oaev-android-notifaccess", 210));

  private final PreviewFeatureService previewFeatureService;
  private final ScenarioService scenarioService;
  private final InjectService injectService;
  private final PayloadService payloadService;
  private final InjectorContractService injectorContractService;
  private final AssetGroupService assetGroupService;
  private final AssetGroupRepository assetGroupRepository;

  public V20261204_Mobile_scenario(
      DataPackService dataPackService,
      PreviewFeatureService previewFeatureService,
      ScenarioService scenarioService,
      InjectService injectService,
      PayloadService payloadService,
      InjectorContractService injectorContractService,
      AssetGroupService assetGroupService,
      AssetGroupRepository assetGroupRepository) {
    super(dataPackService);
    this.previewFeatureService = previewFeatureService;
    this.scenarioService = scenarioService;
    this.injectService = injectService;
    this.payloadService = payloadService;
    this.injectorContractService = injectorContractService;
    this.assetGroupService = assetGroupService;
    this.assetGroupRepository = assetGroupRepository;
  }

  @Override
  protected boolean doProcess(Tenant tenant) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.ANDROID_AGENT)) {
      return false;
    }
    try {
      // Idempotent: the scenario already exists for this tenant.
      if (!scenarioService.findAllByExternalReferenceIn(List.of(SCENARIO_REF)).isEmpty()) {
        return true;
      }
      TxCtx ctx = TxCtx.forTenant(tenant.getId());
      AssetGroup androidGroup = ensureAndroidGroup(tenant);
      Scenario scenario = createScenario(tenant);

      int step = 1;
      for (Step s : CHAIN) {
        Optional<Payload> payload = seededPayload(tenant, s.payloadExternalId());
        if (payload.isEmpty()) {
          log.warn("Mobile scenario: payload {} not seeded, skipping", s.payloadExternalId());
          continue;
        }
        Optional<InjectorContract> contract =
            Optional.ofNullable(
                injectorContractService
                    .injectorContractsOfPayloads(tenant.getId(), List.of(payload.get().getId()))
                    .get(payload.get().getId()));
        if (contract.isEmpty()) {
          log.warn("Mobile scenario: no contract for payload {}", s.payloadExternalId());
          continue;
        }
        injectService.createAndSaveInject(
            ctx,
            null,
            scenario,
            injectInput(step++, payload.get(), contract.get(), androidGroup, s));
      }
      log.info("Seeded the mobile OTP Thief scenario for tenant {}", tenant.getId());
      return true;
    } catch (Exception e) {
      log.error("Failed to seed the mobile scenario for tenant {}", tenant.getId(), e);
      return false;
    }
  }

  /** The payload V20261203 seeded in this tenant: not a catalogue one, which has a repository. */
  private Optional<Payload> seededPayload(Tenant tenant, String externalId) {
    return payloadService.versions(tenant.getId(), externalId).stream()
        .filter(version -> version.getCatalogRepository() == null)
        .findFirst();
  }

  private Scenario createScenario(Tenant tenant) {
    ScenarioInput input = new ScenarioInput();
    input.setName("Mobile — OTP Thief (ATT&CK Mobile demo)");
    input.setCategory("attack-scenario");
    input.setSeverity(Scenario.SEVERITY.high);
    input.setExternalReference(SCENARIO_REF);
    input.setDescription(
        "Simulated mobile malware kill chain on an Android endpoint: evade analysis, fingerprint "
            + "the device, enumerate the abuse surface, then exercise access to contacts, SMS and "
            + "notifications. Each step is tagged ATT&CK Mobile so the MTD/MDM can be checked for "
            + "detection.");
    Scenario scenario = new Scenario();
    scenario.setUpdateAttributes(input);
    scenario.setTenant(tenant);
    return scenarioService.createScenario(scenario);
  }

  private InjectInput injectInput(
      int step, Payload payload, InjectorContract contract, AssetGroup group, Step s) {
    InjectInput input = new InjectInput();
    input.setTitle(step + ". " + payload.getName());
    input.setInjectorContract(contract.getId());
    input.setDependsDuration(s.offsetSeconds());
    input.setAssetGroups(List.of(group.getId()));
    ObjectNode content = JsonNodeFactory.instance.objectNode();
    content.put("obfuscator", "plain-text");
    input.setContent(content);
    return input;
  }

  /** A dynamic asset group of every Android endpoint, created once per tenant. */
  private AssetGroup ensureAndroidGroup(Tenant tenant) {
    return assetGroupRepository
        .findByExternalReferenceAndTenantId(GROUP_REF, tenant.getId())
        .orElseGet(() -> createAndroidGroup(tenant));
  }

  private AssetGroup createAndroidGroup(Tenant tenant) {
    Filters.Filter platform = new Filters.Filter();
    platform.setKey("endpoint_platform");
    platform.setOperator(Filters.FilterOperator.eq);
    platform.setMode(Filters.FilterMode.or);
    platform.setValues(new ArrayList<>(List.of("Android")));

    Filters.FilterGroup filterGroup = new Filters.FilterGroup();
    filterGroup.setMode(Filters.FilterMode.and);
    filterGroup.setFilters(List.of(platform));

    AssetGroup group = new AssetGroup();
    group.setName("All Android endpoints");
    group.setExternalReference(GROUP_REF);
    group.setDynamicFilter(filterGroup);
    return assetGroupService.createAssetGroup(group, tenant.getId());
  }
}
