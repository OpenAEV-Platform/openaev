package io.openaev.utils.fixtures;

import io.openaev.executors.mde.model.MdeMachineAction;
import java.time.Instant;
import java.util.UUID;

public class MdeMachineActionFixture {

  public static MdeMachineAction createPendingMachineAction(String creationDateTimeUtc) {
    MdeMachineAction action = new MdeMachineAction();
    action.setId("action-" + UUID.randomUUID());
    action.setType("LiveResponse");
    action.setStatus("Pending");
    action.setCreationDateTimeUtc(creationDateTimeUtc);
    return action;
  }

  /** A Live Response session in progress on a device, as MDE lists it for a busy device. */
  public static MdeMachineAction createInProgressSession(
      String id, String creationDateTimeUtc, String requestorComment) {
    MdeMachineAction action = createPendingMachineAction(creationDateTimeUtc);
    action.setId(id);
    action.setStatus("InProgress");
    action.setRequestorComment(requestorComment);
    return action;
  }

  public static MdeMachineAction createPendingMachineAction(Instant creationDateTimeUtc) {
    // Instant#toString yields an ISO-8601 UTC value that MdeExecutorClient parses with
    // Instant#parse.
    return createPendingMachineAction(creationDateTimeUtc.toString());
  }
}
