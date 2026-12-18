package io.openaev.executors;

/** Where an EDR action stands on its device. */
public enum ActionState {
  RUNNING,
  // The device has not picked it up: the payload never ran, so it is safe to cancel.
  PENDING,
  // Whether or not the payload ran: the implant report decides.
  ENDED,
  NOT_RUN
}
