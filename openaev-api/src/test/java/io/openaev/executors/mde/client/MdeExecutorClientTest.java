package io.openaev.executors.mde.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MdeExecutorClientTest {

  // readField is a private helper of the Live Response answers (machine action id and status).
  private static String readField(String json, String field) {
    try {
      Method method =
          MdeExecutorClient.class.getDeclaredMethod("readField", String.class, String.class);
      method.setAccessible(true);
      return (String) method.invoke(new MdeExecutorClient(null, null), json, field);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Unable to invoke MdeExecutorClient#readField", e);
    }
  }

  @Test
  @DisplayName("a Live Response answer gives the machine action id and status it names")
  void given_answerWithField_should_readIt() {
    // Act & Assert
    assertThat(readField("{\"id\":\"action-1\",\"status\":\"Pending\"}", "id"))
        .isEqualTo("action-1");
    assertThat(readField("{\"id\":\"action-1\",\"status\":\"Pending\"}", "status"))
        .isEqualTo("Pending");
  }

  @Test
  @DisplayName("an empty, blank-valued or unreadable Live Response answer gives no field")
  void given_answerWithoutField_should_readNull() {
    // Act & Assert
    assertThat(readField(null, "id")).isNull();
    assertThat(readField("  ", "id")).isNull();
    assertThat(readField("{\"status\":\"Pending\"}", "id")).isNull();
    assertThat(readField("{\"id\":\" \"}", "id")).isNull();
    assertThat(readField("{not json", "id")).isNull();
  }
}
