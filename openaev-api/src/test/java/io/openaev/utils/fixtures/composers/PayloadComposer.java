package io.openaev.utils.fixtures.composers;

import io.openaev.api.detection_remediation.dto.PayloadInput;
import io.openaev.database.model.*;
import io.openaev.database.repository.PayloadRepository;
import io.openaev.utils.fixtures.composers.payload_composers.OutputParserComposer;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class PayloadComposer extends ComposerBase<Payload> {

  @Autowired PayloadRepository payloadRepository;

  public class Composer extends InnerComposerBase<Payload> {

    private final Payload payload;
    private Optional<DocumentComposer.Composer> documentComposer = Optional.empty();
    private final List<OutputParserComposer.Composer> outputParserComposers = new ArrayList<>();
    private final List<DetectionRemediationComposer.Composer> detectionRemediationComposers =
        new ArrayList<>();

    public Composer(Payload payload) {
      this.payload = payload;
    }

    public Composer withTenant(Tenant tenant) {
      this.payload.setTenant(tenant);
      return this;
    }

    public Composer withFileDrop(DocumentComposer.Composer newDocumentComposer) {
      if (!(payload instanceof FileDrop)) {
        throw new IllegalArgumentException("Payload is not a FileDrop");
      }
      documentComposer = Optional.of(newDocumentComposer);
      ((FileDrop) payload).setFileDropFile(newDocumentComposer.get());
      return this;
    }

    public Composer withDetectionRemediation(
        DetectionRemediationComposer.Composer detectionRemediationComposer) {
      detectionRemediationComposers.add(detectionRemediationComposer);
      DetectionRemediation detectionRemediation = detectionRemediationComposer.get();
      detectionRemediation.setPayload(payload);
      payload.addDetectionRemediation(detectionRemediation);
      return this;
    }

    public Composer withExecutable(DocumentComposer.Composer newDocumentComposer) {
      if (!(payload instanceof Executable)) {
        throw new IllegalArgumentException("Payload is not a Executable");
      }
      documentComposer = Optional.of(newDocumentComposer);
      ((Executable) payload).setExecutableFile(newDocumentComposer.get());
      return this;
    }

    @Override
    public Composer persist() {
      documentComposer.ifPresent(DocumentComposer.Composer::persist);
      detectionRemediationComposers.forEach(
          DetectionRemediationComposer.Composer::persistSecurityPlatformDependency);
      payload.setId(null);
      // An unattributed write fails on the not-null tenant column: a row the test left without a
      // tenant takes the default one. withTenant, or a tenant set on the entity, attributes it.
      if (payload.getTenant() == null) {
        payload.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      }
      payloadRepository.save(payload);
      return this;
    }

    @Override
    public Composer delete() {
      documentComposer.ifPresent(DocumentComposer.Composer::delete);
      payloadRepository.delete(payload);
      detectionRemediationComposers.forEach(DetectionRemediationComposer.Composer::delete);
      return this;
    }

    @Override
    public Payload get() {
      return this.payload;
    }
  }

  public Composer forPayload(Payload payload) {
    this.generatedItems.add(payload);
    return new Composer(payload);
  }

  public PayloadInput forPayloadInput(
      Payload payload, List<String> attackPatternsIds, List<String> domainIds) {

    PayloadInput input = new PayloadInput();
    input.setType(payload.getType());
    input.setName(payload.getName());
    input.setPlatforms(payload.getPlatforms());
    input.setDescription(payload.getDescription());
    input.setExecutionArch(payload.getExecutionArch());
    input.setArguments(payload.getArguments());
    input.setPrerequisites(payload.getPrerequisites());
    input.setCleanupExecutor(payload.getCleanupExecutor());
    input.setCleanupCommand(payload.getCleanupCommand());
    input.setTagIds(new ArrayList<>());
    input.setDetectionRemediations(new ArrayList<>());
    input.setOutputParsers(new HashSet<>());
    input.setDomainIds(domainIds);
    input.setAttackPatternsIds(attackPatternsIds);
    switch (payload) {
      case Command command -> {
        input.setExecutor(command.getExecutor());
        input.setContent(command.getContent());
      }
      case DnsResolution dnsResolution -> input.setHostname(dnsResolution.getHostname());
      case Executable executable -> executable.setExecutableFile(executable.getExecutableFile());
      case FileDrop fileDrop -> fileDrop.setFileDropFile(fileDrop.getFileDropFile());
      default -> {}
    }

    return input;
  }
}
