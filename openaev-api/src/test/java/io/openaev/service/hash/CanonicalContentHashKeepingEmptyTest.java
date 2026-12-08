package io.openaev.service.hash;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.rest.document.DocumentService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("Canonical hash that keeps empty values")
class CanonicalContentHashKeepingEmptyTest {

  private final ObjectMapper mapper = new ObjectMapper();
  @Mock private DocumentService documentService;

  private JsonNode json(String text) throws Exception {
    return mapper.readTree(text);
  }

  @Test
  @DisplayName("Given an empty label and a missing one, should give two hashes")
  void given_emptyAndMissingLabel_should_giveTwoHashes() throws Exception {
    // -- ARRANGE --
    JsonNode emptyFrench = json("{\"labels\":{\"en\":\"One\",\"fr\":\"\"}}");
    JsonNode noFrench = json("{\"labels\":{\"en\":\"One\"}}");

    // -- ACT & ASSERT --
    assertThat(CanonicalContent.hashKeepingEmpty(emptyFrench))
        .isNotEqualTo(CanonicalContent.hashKeepingEmpty(noFrench));
    assertThat(new CanonicalContent(documentService).hash(emptyFrench))
        .as("the payload hash drops empty values on purpose")
        .isEqualTo(new CanonicalContent(documentService).hash(noFrench));
  }

  @Test
  @DisplayName("Given the same members in another order, should give the same hash")
  void given_sameMembersInAnotherOrder_should_giveTheSameHash() throws Exception {
    // -- ACT & ASSERT --
    assertThat(CanonicalContent.hashKeepingEmpty(json("{\"a\":1,\"b\":{\"c\":\"\",\"d\":[]}}")))
        .isEqualTo(
            CanonicalContent.hashKeepingEmpty(json("{\"b\":{\"d\":[],\"c\":\"\"},\"a\":1}")));
  }

  @Test
  @DisplayName("Given content with no empty value, should give the payload hash")
  void given_noEmptyValue_should_giveThePayloadHash() throws Exception {
    // -- ARRANGE --
    JsonNode content = json("{\"labels\":{\"en\":\"One\",\"fr\":\"Un\"},\"ids\":[\"T1059\"]}");

    // -- ACT & ASSERT --
    assertThat(CanonicalContent.hashKeepingEmpty(content))
        .isEqualTo(new CanonicalContent(documentService).hash(content));
  }
}
