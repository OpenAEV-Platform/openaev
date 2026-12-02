package io.openaev.asm;

import static io.openaev.utils.pagination.PaginationUtils.buildPaginationJPA;

import io.openaev.database.model.AsmFinding;
import io.openaev.database.repository.AsmFindingRepository;
import io.openaev.database.specification.AsmFindingSpecification;
import io.openaev.utils.pagination.SearchPaginationInput;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AsmFindingService {

  private final AsmFindingRepository asmFindingRepository;

  // -- SEARCH --

  @Transactional(readOnly = true)
  public Page<AsmFinding> searchByAsset(
      String assetId, SearchPaginationInput searchPaginationInput) {
    return buildPaginationJPA(
        (specification, pageable) ->
            asmFindingRepository.findAll(
                AsmFindingSpecification.ofAsset(assetId).and(specification), pageable),
        searchPaginationInput,
        AsmFinding.class);
  }

  @Transactional(readOnly = true)
  public Page<AsmFinding> searchByFinding(
      String findingId, SearchPaginationInput searchPaginationInput) {
    return buildPaginationJPA(
        (specification, pageable) ->
            asmFindingRepository.findAll(
                AsmFindingSpecification.ofFinding(findingId).and(specification), pageable),
        searchPaginationInput,
        AsmFinding.class);
  }
}
