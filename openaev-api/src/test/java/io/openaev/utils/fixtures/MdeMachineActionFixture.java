package io.openaev.utils.fixtures;

import io.openaev.executors.mde.client.MdeExecutorClient;
import io.openaev.executors.mde.model.MdeMachineAction;

public class MdeMachineActionFixture {

  /** The requestor MDE shows on the actions of the OpenAEV App Registration. */
  public static final String OPENAEV_REQUESTOR = "MDE_OpenAEV";

  public static MdeMachineAction createMachineAction(
      String id, String status, String creationDateTimeUtc, String requestorComment) {
    MdeMachineAction action = new MdeMachineAction();
    action.setId(id);
    action.setType("LiveResponse");
    action.setStatus(status);
    action.setCreationDateTimeUtc(creationDateTimeUtc);
    action.setRequestorComment(requestorComment);
    return action;
  }

  /** A session OpenAEV started, still running on the MDE side. */
  public static MdeMachineAction createOpenAevInProgressMachineAction(
      String id, String creationDateTimeUtc) {
    MdeMachineAction action =
        createMachineAction(
            id, "InProgress", creationDateTimeUtc, MdeExecutorClient.PAYLOAD_EXECUTION_COMMENT);
    action.setRequestor(OPENAEV_REQUESTOR);
    return action;
  }
}
