package io.openaev.api.marking_definition;

import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.openaev.api.marking_definition.dto.MarkingDefinitionImportExport;
import io.openaev.database.model.MarkingDefinition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("MarkingDefinitionMapper")
class MarkingDefinitionMapperTest {

  @Test
  @DisplayName("given_values_should_buildAnUnprotectedDefinitionOfTheTenant")
  void given_values_should_buildAnUnprotectedDefinitionOfTheTenant() {
    // Act
    MarkingDefinition entity =
        MarkingDefinitionMapper.toEntity(
            "tenant-1", "TLP", "TLP:AMBER", "#ffc107", 3, "marking-definition--stix");

    // Assert
    assertEquals("TLP", entity.getType());
    assertEquals("TLP:AMBER", entity.getDefinition());
    assertEquals("#ffc107", entity.getColor());
    assertEquals(3, entity.getOrder());
    assertEquals("marking-definition--stix", entity.getStixId());
    assertFalse(entity.getProtectedDefinition());
    assertEquals("tenant-1", entity.getTenant().getId());
  }

  @Test
  @DisplayName("given_aMarking_should_giveTheFourColumnsAsTextWithNoIdOrTenant")
  void given_aMarking_should_giveTheFourColumnsAsTextWithNoIdOrTenant() {
    // Arrange
    MarkingDefinition marking = createMarkingDefinition("TLP", "TLP:AMBER", 3, "#ffc107");

    // Act
    MarkingDefinitionImportExport row = MarkingDefinitionMapper.toCsvExport(marking);

    // Assert
    assertEquals("TLP", row.getType());
    assertEquals("TLP:AMBER", row.getDefinition());
    assertEquals("#ffc107", row.getColor());
    assertEquals("3", row.getOrder());
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"=SUM(A1)", "+1", "-1", "@cmd", "\tx", "\rx"})
  @DisplayName("given_aTypeOrDefinitionStartingAFormula_should_putAQuoteInFront")
  void given_aTypeOrDefinitionStartingAFormula_should_putAQuoteInFront(String value) {
    // Arrange
    MarkingDefinition marking = createMarkingDefinition(value, value, 1, "#ffc107");

    // Act
    MarkingDefinitionImportExport row = MarkingDefinitionMapper.toCsvExport(marking);

    // Assert
    assertEquals("'" + value, row.getType());
    assertEquals("'" + value, row.getDefinition());
  }
}
