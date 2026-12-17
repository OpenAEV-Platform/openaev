package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.database.model.Injector;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Fields a registration compares to decide on the audit event")
class InjectorServiceAuditFieldsTest {

  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  @DisplayName(
      "Given the injector's audit state, should compare every field of it a registration writes")
  void given_theAuditState_should_compareEveryFieldARegistrationWrites() {
    // -- ARRANGE --
    Injector injector = new Injector();
    injector.setId("injector-id");
    injector.setName("name");
    injector.setType("type");
    injector.setCommit("commit");
    injector.setExecutorCommands(Map.of("linux", "run"));

    // -- ACT --
    Set<String> audited = new HashSet<>(injector.significantState(mapper).keySet());
    audited.removeAll(InjectorService.NOT_WRITTEN_BY_REGISTRATION);

    // -- ASSERT --
    // A new audited field of Injector fails here: add it to injectorFields when a registration
    // writes it, else to NOT_WRITTEN_BY_REGISTRATION.
    assertThat(InjectorService.injectorFields(injector).keySet())
        .containsExactlyInAnyOrderElementsOf(audited);
  }
}
