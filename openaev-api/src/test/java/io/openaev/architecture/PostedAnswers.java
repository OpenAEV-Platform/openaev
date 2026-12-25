package io.openaev.architecture;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

/** The answer to a JSON body posted to the API, status and body as one JSON document. */
final class PostedAnswers {

  private PostedAnswers() {}

  static String answerTo(MockMvc mvc, String uri, String body) throws Exception {
    MockHttpServletResponse response =
        mvc.perform(post(uri).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
            .andReturn()
            .getResponse();
    String answerBody = response.getContentAsString(StandardCharsets.UTF_8);
    return "{\"status\": %d, \"body\": %s}"
        .formatted(response.getStatus(), answerBody.isEmpty() ? "null" : answerBody);
  }
}
