package io.openaev.service.catalog_connectors;

import static io.openaev.service.catalog_connectors.CatalogConnectorIngestionService.toContainerImage;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.service.catalog_connectors.CatalogConnectorIngestionService.ContainerImage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("Catalog connector container image")
class CatalogConnectorContainerImageTest {

  @ParameterizedTest(name = "{0} + {1} -> {2}:{3}")
  @DisplayName("Given a catalog image and version, should keep the tag the image names")
  @CsvSource({
    "openaev/collector-xtm-one, rolling, openaev/collector-xtm-one, rolling",
    "openaev/collector-xtm-one:hackathon-team-4, rolling, openaev/collector-xtm-one, hackathon-team-4",
    "registry.example.com:5000/openaev/collector, rolling, registry.example.com:5000/openaev/collector, rolling",
    "registry.example.com:5000/openaev/collector:1.2.3, rolling, registry.example.com:5000/openaev/collector, 1.2.3",
    "openaev/collector@sha256:abc, rolling, openaev/collector@sha256:abc, rolling",
  })
  void given_catalogImage_should_keepItsTag(
      String image, String version, String expectedImage, String expectedVersion) {
    // Act
    ContainerImage containerImage = toContainerImage(image, version);

    // Assert
    assertThat(containerImage).isEqualTo(new ContainerImage(expectedImage, expectedVersion));
  }
}
