package io.openaev.migration;

import static io.openaev.migration.MigrationTestHelper.contextOn;
import static io.openaev.migration.MigrationTestHelper.withConnection;
import static io.openaev.utils.fixtures.UserFixture.getUser;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.User;
import io.openaev.database.model.UserType;
import io.openaev.utils.fixtures.composers.UserComposer;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * Verifies which existing accounts the migration turns into service accounts. The test transaction
 * rolls back what it touches.
 */
@Transactional
@DisplayName("Migration V6_20261223170000000: add user type")
class AddUserTypeMigrationTest extends IntegrationTest {

  @Autowired private V6_20261223170000000__Add_user_type migration;
  @Autowired private UserComposer userComposer;

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({
    "service-%s@openaev.invalid, SERVICE",
    "connector-opencti-%s@openaev.invalid, SERVICE",
    "connector-catalog-%s@openaev.invalid, SERVICE",
    "%s@xtm.openaev.filigran.io, SERVICE",
    "person-%s@filigran.io, STANDARD"
  })
  @DisplayName("Given an existing account should give it the type of its email, a rerun included")
  void given_existingAccount_should_giveItTheTypeOfItsEmail(String email, UserType expected) {
    // Arrange
    User user =
        userComposer
            .forUser(getUser("Migration", "Type", email.formatted(UUID.randomUUID())))
            .persist()
            .get();
    entityManager.flush();

    // Act
    withConnection(entityManager, connection -> migration.migrate(contextOn(connection)));
    withConnection(entityManager, connection -> migration.migrate(contextOn(connection)));

    // Assert
    entityManager.clear();
    assertThat(entityManager.find(User.class, user.getId()).getType()).isEqualTo(expected);
  }
}
