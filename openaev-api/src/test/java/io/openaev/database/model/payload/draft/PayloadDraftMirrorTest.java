package io.openaev.database.model.payload.draft;

import static java.util.Map.entry;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.openaev.database.model.AiAttack;
import io.openaev.database.model.Command;
import io.openaev.database.model.ContractOutputElement;
import io.openaev.database.model.DetectionRemediation;
import io.openaev.database.model.DnsResolution;
import io.openaev.database.model.Executable;
import io.openaev.database.model.FileDrop;
import io.openaev.database.model.NetworkTraffic;
import io.openaev.database.model.OutputParser;
import io.openaev.database.model.Payload;
import io.openaev.database.model.RegexGroup;
import jakarta.persistence.Column;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Transient;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.hibernate.annotations.Formula;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Every persistent field of a payload version, its types and its child objects has a counterpart on
 * the draft model: same column (or same collection name), same Java type, with the version's
 * classes replaced by their draft mirrors. A field added to {@link Payload} fails this test until
 * the draft mirrors it, or until it is listed in {@link #NOT_MIRRORED} with its reason.
 */
@DisplayName("The draft model mirrors every content field of a payload version")
class PayloadDraftMirrorTest {

  private static final Map<Class<?>, Class<?>> MIRRORS =
      Map.ofEntries(
          entry(Payload.class, PayloadDraft.class),
          entry(Command.class, CommandDraft.class),
          entry(Executable.class, ExecutableDraft.class),
          entry(FileDrop.class, FileDropDraft.class),
          entry(DnsResolution.class, DnsResolutionDraft.class),
          entry(NetworkTraffic.class, NetworkTrafficDraft.class),
          entry(AiAttack.class, AiAttackDraft.class),
          entry(DetectionRemediation.class, PayloadDraftDetectionRemediation.class),
          entry(OutputParser.class, PayloadDraftOutputParser.class),
          entry(ContractOutputElement.class, PayloadDraftContractOutputElement.class),
          entry(RegexGroup.class, PayloadDraftRegexGroup.class));

  // Fields of a version a draft does not copy.
  private static final Set<String> NOT_MIRRORED =
      Set.of(
          // A draft has its own id, its own audit dates and its own author (draft_*):
          "Payload.id",
          "Payload.createdAt",
          "Payload.updatedAt",
          "Payload.author",
          // Belong to a version or to its identity, set at publish:
          "Payload.identity",
          "Payload.version",
          "Payload.contentHash",
          "Payload.status",
          "Payload.base",
          "Payload.grants",
          // Repeat the discriminator for the content hash; the draft maps the discriminator once:
          "Command.type",
          "Executable.type",
          "FileDrop.type",
          "DnsResolution.type",
          "NetworkTraffic.type",
          "AiAttack.type",
          // Link to the parent version; the draft child links to the draft:
          "DetectionRemediation.payload",
          "OutputParser.payload");

  static List<Class<?>> versionClasses() {
    return new ArrayList<>(MIRRORS.keySet());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("versionClasses")
  @DisplayName("given a version class, should find each of its fields on its draft mirror")
  void given_versionClass_should_findEachFieldOnItsDraftMirror(Class<?> versionClass) {
    // Arrange
    Class<?> draftClass = MIRRORS.get(versionClass);
    Map<String, Field> draftFields =
        persistentFields(draftClass).stream().collect(Collectors.toMap(this::key, f -> f));

    // Act
    List<String> missing =
        persistentFields(versionClass).stream()
            .filter(f -> !NOT_MIRRORED.contains(versionClass.getSimpleName() + "." + f.getName()))
            .filter(
                f ->
                    Optional.ofNullable(draftFields.get(key(f)))
                        .map(
                            d ->
                                !mirrorOf(f.getGenericType())
                                    .equals(d.getGenericType().getTypeName()))
                        .orElse(true))
            .map(f -> f.getName() + " (" + key(f) + ", " + mirrorOf(f.getGenericType()) + ")")
            .toList();

    // Assert
    assertEquals(
        List.of(),
        missing,
        draftClass.getSimpleName()
            + " must mirror these fields of "
            + versionClass.getSimpleName());
  }

  private static List<Field> persistentFields(Class<?> type) {
    return Arrays.stream(type.getDeclaredFields())
        .filter(f -> !Modifier.isStatic(f.getModifiers()))
        .filter(f -> !Modifier.isTransient(f.getModifiers()))
        .filter(f -> !f.isAnnotationPresent(Transient.class))
        .filter(f -> !f.isAnnotationPresent(Formula.class))
        .toList();
  }

  // The column a field maps, or its name for a collection or an embedded object.
  private String key(Field field) {
    if (field.isAnnotationPresent(Column.class)) {
      return field.getAnnotation(Column.class).name();
    }
    if (field.isAnnotationPresent(JoinColumn.class)) {
      return field.getAnnotation(JoinColumn.class).name();
    }
    return field.getName();
  }

  // The type name a draft field must have: the version's type, its mirrored classes replaced. A
  // nested type of a mirrored class (Payload$PAYLOAD_EXECUTION_ARCH) is shared, not replaced.
  private static String mirrorOf(Type type) {
    String name = type.getTypeName();
    for (Map.Entry<Class<?>, Class<?>> mirror : MIRRORS.entrySet()) {
      name =
          name.replaceAll(
              "(?<![\\w.$])" + Pattern.quote(mirror.getKey().getName()) + "(?![\\w$])",
              mirror.getValue().getName());
    }
    return name;
  }
}
