package io.openaev.utils.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import io.openaev.api.injector.dto.InjectorSimple;
import io.openaev.database.model.Finding;
import io.openaev.database.raw.RawFindingSource;
import io.openaev.rest.finding.form.FindingSimple;
import io.openaev.service.AssetGroupService;
import io.openaev.service.finding.FindingOccurrenceService;
import io.openaev.utils.fixtures.FindingFixture;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("FindingMapper tests")
class FindingMapperTest {

  @Mock private EndpointMapper endpointMapper;
  @Mock private AssetGroupMapper assetGroupMapper;
  @Mock private ExerciseMapper exerciseMapper;
  @Mock private InjectMapper injectMapper;
  @Mock private AssetGroupService assetGroupService;
  @Mock private FindingOccurrenceService findingOccurrenceService;

  private FindingMapper buildMapper() {
    return new FindingMapper(
        endpointMapper,
        assetGroupMapper,
        exerciseMapper,
        injectMapper,
        assetGroupService,
        findingOccurrenceService);
  }

  private static RawFindingSource source(String findingId, String id, String name, String type) {
    return new RawFindingSource() {
      @Override
      public String getFindingId() {
        return findingId;
      }

      @Override
      public String getInjectorId() {
        return id;
      }

      @Override
      public String getInjectorName() {
        return name;
      }

      @Override
      public String getInjectorType() {
        return type;
      }
    };
  }

  @Nested
  @DisplayName("Sources of a finding")
  class Sources {

    @Test
    @DisplayName("Should expose each injector of the finding in the order of the service")
    void given_sourcesOfTheFinding_should_exposeThemInOrder() {
      // Arrange
      Finding finding = FindingFixture.createDefaultTextFinding();
      finding.setId("finding-id");
      when(findingOccurrenceService.sourcesByFindingId(any()))
          .thenReturn(
              Map.of(
                  finding.getId(),
                  List.of(
                      source(finding.getId(), "email-id", "Email", "openaev_email"),
                      source(finding.getId(), "nuclei-id", "Nuclei", "openaev_nuclei"))));

      // Act
      FindingSimple output = buildMapper().toFindingSimple(finding);

      // Assert
      assertThat(output.sources())
          .containsExactly(
              InjectorSimple.builder().id("email-id").name("Email").type("openaev_email").build(),
              InjectorSimple.builder()
                  .id("nuclei-id")
                  .name("Nuclei")
                  .type("openaev_nuclei")
                  .build());
    }

    @Test
    @DisplayName("Should return an empty list, not null, when the finding has no source")
    void given_aFindingWithoutSource_should_returnNoSource() {
      // Arrange
      Finding finding = FindingFixture.createDefaultTextFinding();
      when(findingOccurrenceService.sourcesByFindingId(any())).thenReturn(Map.of());

      // Act
      FindingSimple output = buildMapper().toFindingSimple(finding);

      // Assert
      assertThat(output.sources()).isNotNull().isEmpty();
    }
  }
}
