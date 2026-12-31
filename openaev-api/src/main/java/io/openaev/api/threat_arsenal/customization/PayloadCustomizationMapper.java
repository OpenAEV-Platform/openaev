package io.openaev.api.threat_arsenal.customization;

import io.openaev.api.threat_arsenal.customization.dto.PayloadCustomizationOutput;
import io.openaev.database.model.InjectorContract;

public class PayloadCustomizationMapper {

  private PayloadCustomizationMapper() {}

  public static PayloadCustomizationOutput toOutput(InjectorContract baseAction) {
    return new PayloadCustomizationOutput(baseAction.getId(), baseAction.getPayload().getVersion());
  }
}
