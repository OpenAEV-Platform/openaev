package io.openaev.execution;

import io.openaev.rest.inject.service.AssetToExecute;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.utils.mapper.AssetGroupMapper;
import io.openaev.utils.mapper.EndpointMapper;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ExecutableInjectDTOMapper {

  final EndpointMapper endpointMapper;
  final AssetGroupMapper assetGroupMapper;
  final InjectService injectService;

  public ExecutableInjectDTO toExecutableInjectDTO(
      ExecutableInject executableInject, String authorisationCode, Set<String> documentIds) {
    // Marking-filtered, flat asset list: executors pre-cache it via cacheAssetsToExecute(...);
    // direct callers that don't (e.g. atomic testing, chaining) fall back to resolving it fresh
    // here - same fallback pattern as AbstractTechnicalBehavior. Using executableInject.getAssets()
    // directly would bypass the marking filter entirely, since that field is the original,
    // unfiltered list set once at ExecutableInject construction.
    List<AssetToExecute> assetsToExecute = executableInject.getAssetsToExecute();
    if (assetsToExecute == null) {
      assetsToExecute =
          injectService.resolveAllAssetsToExecute(executableInject.getInjection().getInject());
    }
    List<String> credentialReferenceIds =
        executableInject.credentialReferenceIds(
            injectService.targetsSentToInjector(
                executableInject.getInjection().getInject(), assetsToExecute));
    return ExecutableInjectDTO.builder()
        .injection(executableInject.getInjection())
        .assets(
            assetsToExecute.stream()
                // AI targets are resolved by their own injector from the asset group
                .flatMap(asset -> asset.endpoint().stream())
                .map(endpointMapper::toEndpointTargetOutput)
                .collect(Collectors.toSet()))
        // NOT marking-filtered: asset groups carry no marking of their own - whether/how a group
        // should be marking-aware is still an open, deliberately deferred decision - and the
        // downstream injector resolves non-endpoint members (e.g. AI targets) from the group
        // independently of the flat asset list above. Filtering this set depends on that decision
        // landing first.
        .assetGroups(
            executableInject.getAssetGroups().stream()
                .map(assetGroupMapper::toAssetGroupSimple)
                .collect(Collectors.toSet()))
        .attachments(
            authorisationCode != null
                ? ExecutableInjectDTO.Attachments.builder()
                    .credentialReferences(credentialReferenceIds)
                    .documentIds(List.copyOf(documentIds))
                    .authorisationCode(authorisationCode)
                    .build()
                : null)
        .build();
  }
}
