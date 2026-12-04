package io.openaev.rest.payload;

import static java.time.Instant.now;

import io.openaev.database.model.DetectionRemediation;
import io.openaev.database.model.Payload;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.repository.SecurityPlatformRepository;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.payload.form.DetectionRemediationInput;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Component;

@Slf4j
@RequiredArgsConstructor
@Component
public class DetectionRemediationUtils {

  private final SecurityPlatformRepository securityPlatformRepository;

  public <T> void copy(List<T> detectionRemediations, Payload target, boolean copyId) {
    if (detectionRemediations == null) {
      return;
    }
    Instant now = now();
    // Read before the payload's list is replaced: an id is carried over only when it names one
    // of these rows, once. The id of a remediation of another payload is dropped, so a new row is
    // created.
    Set<String> ownIds = new HashSet<>();
    if (copyId) {
      target.getDetectionRemediations().forEach(own -> ownIds.add(own.getId()));
    }

    List<DetectionRemediation> newDetectionRemediations =
        detectionRemediations.stream()
            .map(dRemediation -> copy(dRemediation, target, ownIds, now))
            .toList();

    target.setDetectionRemediations(new ArrayList<>(newDetectionRemediations));
  }

  private <T> DetectionRemediation copy(
      T detectionRemediation, Payload target, Set<String> ownIds, Instant now) {

    DetectionRemediation newDetectionRemediation = new DetectionRemediation();
    newDetectionRemediation.setPayload(target);
    newDetectionRemediation.setCreationDate(now);
    newDetectionRemediation.setUpdateDate(now);

    if (detectionRemediation instanceof DetectionRemediationInput) {
      copy((DetectionRemediationInput) detectionRemediation, newDetectionRemediation, ownIds);
    } else if (detectionRemediation instanceof DetectionRemediation) {
      copy((DetectionRemediation) detectionRemediation, newDetectionRemediation, ownIds);
    }
    return newDetectionRemediation;
  }

  private void copy(
      DetectionRemediationInput input,
      DetectionRemediation newDetectionRemediation,
      Set<String> ownIds) {
    BeanUtils.copyProperties(input, newDetectionRemediation, "id");

    // The platform id comes from the request body: it resolves in the tenant of the payload the
    // rule is written on, so an id of another tenant is an unknown id.
    SecurityPlatform securityPlatform =
        securityPlatformRepository
            .findByIdAndTenantId(
                input.getSecurityPlatformId(),
                newDetectionRemediation.getPayload().getTenant().getId())
            .orElseThrow(
                () ->
                    new ElementNotFoundException(
                        "Security platform not found: " + input.getSecurityPlatformId()));
    newDetectionRemediation.setSecurityPlatform(securityPlatform);

    if (input.getId() != null && ownIds.remove(input.getId())) {
      newDetectionRemediation.setId(input.getId());
    }
  }

  private void copy(
      DetectionRemediation origin,
      DetectionRemediation newDetectionRemediation,
      Set<String> ownIds) {
    BeanUtils.copyProperties(origin, newDetectionRemediation, "id");

    newDetectionRemediation.setSecurityPlatform(origin.getSecurityPlatform());

    if (origin.getId() != null && ownIds.remove(origin.getId())) {
      newDetectionRemediation.setId(origin.getId());
    }
  }
}
