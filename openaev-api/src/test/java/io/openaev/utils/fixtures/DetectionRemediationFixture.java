package io.openaev.utils.fixtures;

import io.openaev.database.model.DetectionRemediation;
import io.openaev.jsonapi.Relationship;
import io.openaev.jsonapi.ResourceIdentifier;
import io.openaev.jsonapi.ResourceObject;
import io.openaev.rest.payload.form.DetectionRemediationInput;
import java.util.HashMap;
import java.util.Map;

public class DetectionRemediationFixture {

  public static DetectionRemediation createDefaultDetectionRemediation() {
    DetectionRemediation detectionRemediation = new DetectionRemediation();
    detectionRemediation.setValues("I have a rule");
    detectionRemediation.setAuthorRule(DetectionRemediation.AUTHOR_RULE.HUMAN);
    return detectionRemediation;
  }

  public static DetectionRemediationInput createDetectionRemediationInput(
      String id, String securityPlatformId, String values) {
    DetectionRemediationInput input = new DetectionRemediationInput();
    input.setId(id);
    input.setSecurityPlatformId(securityPlatformId);
    input.setValues(values);
    return input;
  }

  public static ResourceObject buildDetectionRemediationResource(
      String remediationId, String values, String securityPlatformType, String securityPlatformId) {
    Map<String, Object> attributes = new HashMap<>();
    attributes.put("detection_remediation_values", values);
    attributes.put("author_rule", "HUMAN");

    Map<String, Relationship> relationships = new HashMap<>();
    if (securityPlatformType != null && securityPlatformId != null) {
      relationships.put(
          "detection_remediation_security_platform",
          new Relationship(new ResourceIdentifier(securityPlatformId, securityPlatformType)));
    }

    return new ResourceObject(remediationId, "detection_remediations", attributes, relationships);
  }
}
