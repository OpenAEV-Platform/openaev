package io.openaev.integration.impl.injectors.openaev;

import static io.openaev.integration.impl.injectors.openaev.OpenaevImplantCommandBuilder.ANDROID_IMPLANT_MARKER;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.openaev.database.model.Endpoint;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class OpenaevImplantCommandBuilderTest {

  @Nested
  @DisplayName("Android executor commands")
  class AndroidExecutorCommands {

    @ParameterizedTest
    @EnumSource(
        value = Endpoint.PLATFORM_ARCH.class,
        names = {"arm64", "x86_64"})
    @DisplayName("each Android arch gets the implant marker as its command")
    void given_androidArch_should_haveImplantMarkerCommand(Endpoint.PLATFORM_ARCH arch) {
      // Act
      Map<String, String> commands = OpenaevImplantCommandBuilder.buildExecutorCommands(60);

      // Assert
      assertEquals(
          ANDROID_IMPLANT_MARKER, commands.get(Endpoint.PLATFORM_TYPE.Android.name() + "." + arch));
    }
  }
}
