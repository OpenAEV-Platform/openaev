package io.openaev.utils.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.api.injector.dto.InjectorSimple;
import io.openaev.database.model.Finding;
import io.openaev.database.model.Tenant;
import io.openaev.database.raw.RawFindingSource;
import io.openaev.rest.finding.form.FindingSimple;
import io.openaev.service.AssetGroupService;
import io.openaev.utils.fixtures.FindingFixture;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;

@ExtendWith(MockitoExtension.class)
@DisplayName("FindingMapper tests")
class FindingMapperTest {

  @Mock private EndpointMapper endpointMapper;
  @Mock private AssetGroupMapper assetGroupMapper;
  @Mock private ExerciseMapper exerciseMapper;
  @Mock private InjectMapper injectMapper;
  @Mock private AssetGroupService assetGroupService;

  private FindingMapper buildMapper() {
    return new FindingMapper(
        endpointMapper, assetGroupMapper, exerciseMapper, injectMapper, assetGroupService);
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
      Map<String, List<RawFindingSource>> sourcesMap =
          Map.of(
              finding.getId(),
              List.of(
                  source(finding.getId(), "email-id", "Email", "openaev_email"),
                  source(finding.getId(), "nuclei-id", "Nuclei", "openaev_nuclei")));

      // Act
      FindingSimple output = buildMapper().toFindingSimple(finding, sourcesMap);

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

      // Act
      FindingSimple output = buildMapper().toFindingSimple(finding, Map.of());

      // Assert
      assertThat(output.sources()).isNotNull().isEmpty();
    }
  }

  @Nested
  @DisplayName("CVSS score of a CVE finding")
  class CvssScore {

    @Test
    @DisplayName("Should give each CVE the score of its own tenant, whatever its id case")
    void given_aPageOfFindings_should_exposeTheScoreOfTheCveOnly() {
      // Arrange
      Finding cve = FindingFixture.createDefaultCveFindingWithRandomTitle();
      cve.setValue("cve-2024-3094");
      Finding unknownCve = FindingFixture.createDefaultCveFindingWithRandomTitle();
      unknownCve.setValue("CVE-2000-0001");
      Finding text = FindingFixture.createDefaultTextFinding();
      Finding otherTenantCve = FindingFixture.createDefaultCveFindingWithRandomTitle();
      otherTenantCve.setValue("CVE-2024-3094");
      otherTenantCve.setTenant(new Tenant("other-tenant"));
      Finding tenantWithoutScoreCve = FindingFixture.createDefaultCveFindingWithRandomTitle();
      tenantWithoutScoreCve.setValue("CVE-2024-3094");
      tenantWithoutScoreCve.setTenant(new Tenant("tenant-without-score"));
      PageImpl<Finding> page =
          new PageImpl<>(List.of(cve, unknownCve, text, otherTenantCve, tenantWithoutScoreCve));

      // Act
      List<FindingSimple> rows =
          buildMapper()
              .toFindingSimplePage(
                  page,
                  Set.of(),
                  Map.of(),
                  Map.of(
                      Tenant.DEFAULT_TENANT_UUID,
                      Map.of("CVE-2024-3094", new BigDecimal("9.8")),
                      "other-tenant",
                      Map.of("CVE-2024-3094", new BigDecimal("3.1"))))
              .getContent();

      // Assert
      assertThat(rows.get(0).cvssScore()).isEqualByComparingTo("9.8");
      assertThat(rows.get(1).cvssScore()).isNull();
      assertThat(rows.get(2).cvssScore()).isNull();
      assertThat(rows.get(3).cvssScore()).isEqualByComparingTo("3.1");
      assertThat(rows.get(4).cvssScore()).isNull();
    }
  }
}
