package io.openaev.rest.payload;

import com.jayway.jsonpath.JsonPath;
import org.springframework.test.web.servlet.ResultActions;

/** Saving a local payload adds a version: what a save wrote is read on the payload it returns. */
final class PayloadSaveResponse {

  private PayloadSaveResponse() {}

  static String savedPayloadId(ResultActions save) throws Exception {
    return JsonPath.read(save.andReturn().getResponse().getContentAsString(), "$.payload_id");
  }
}
