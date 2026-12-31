package io.openaev.database.model;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.exception.ActionRefusedException;
import io.openaev.exception.ProtectedEntityException;
import io.openaev.utils.fixtures.TagFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("Protectable: the one check of protected (Danger Zone) entities")
class ProtectableTest {

  @Nested
  @DisplayName("assertNotProtected")
  class AssertNotProtected {

    @Test
    @DisplayName("Given a protected group, should refuse with the group's message")
    void given_protectedGroup_should_refuseWithGroupMessage() {
      // Arrange
      Group group = new Group();
      group.setProtectedGroup(true);

      // Act & Assert
      assertThatThrownBy(() -> Protectable.assertNotProtected(group, "deleted"))
          .isInstanceOf(ProtectedEntityException.class)
          .isInstanceOf(ActionRefusedException.class)
          .hasMessage("The administrators group is protected (Danger Zone) and cannot be deleted");
    }

    @Test
    @DisplayName("Given a protected marking definition, should name it in the message")
    void given_protectedMarkingDefinition_should_nameItInMessage() {
      // Arrange
      MarkingDefinition marking = new MarkingDefinition();
      marking.setDefinition("TLP:RED");
      marking.setProtectedDefinition(true);

      // Act & Assert
      assertThatThrownBy(() -> Protectable.assertNotProtected(marking, "updated"))
          .isInstanceOf(ProtectedEntityException.class)
          .hasMessage(
              "The marking definition TLP:RED is protected (Danger Zone) and cannot be updated");
    }

    @Test
    @DisplayName("Given a reserved tag rule, should name its tag in the message")
    void given_reservedTagRule_should_nameItsTagInMessage() {
      // Arrange
      TagRule tagRule = new TagRule();
      tagRule.setTag(TagFixture.getTagWithText("opencti"));

      // Act & Assert
      assertThatThrownBy(() -> Protectable.assertNotProtected(tagRule, "deleted"))
          .isInstanceOf(ProtectedEntityException.class)
          .hasMessage(
              "The rule of the tag opencti is protected (Danger Zone) and cannot be deleted");
    }

    @Test
    @DisplayName("Given entities not protected, should let the action through")
    void given_unprotectedEntities_should_letActionThrough() {
      // Arrange
      Group group = new Group();
      MarkingDefinition marking = new MarkingDefinition();
      TagRule tagRule = new TagRule();
      tagRule.setTag(TagFixture.getTagWithText("custom"));

      // Act & Assert
      assertThatCode(
              () -> {
                Protectable.assertNotProtected(group, "deleted");
                Protectable.assertNotProtected(marking, "deleted");
                Protectable.assertNotProtected(tagRule, "deleted");
              })
          .doesNotThrowAnyException();
    }
  }
}
