package io.openaev.asm;

import io.openaev.database.model.AsmFinding;
import io.openaev.database.model.AsmFindingType;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Vulnerability;
import io.openaev.rest.inject.form.InjectAssistantInput;
import io.openaev.rest.inject.service.InjectAssistantService;
import io.openaev.rest.vulnerability.service.VulnerabilityService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AsmCoverageService {
    private static final List<AsmFindingType> supportedTypes = List.of(AsmFindingType.CVE);
    private final VulnerabilityService vulnerabilityService;
    private final InjectAssistantService injectAssistantService;

    public void coverAsmFindingsForTarget(Endpoint target, List<AsmFinding> asmFindings) {

    }

    private Set<Vulnerability> resolveVulnerabilities(List<AsmFinding> findings) {
        return vulnerabilityService.getVulnerabilitiesByExternalIds(findings.stream().map(AsmFinding::getExternalId).collect(Collectors.toSet()));
    }
}
