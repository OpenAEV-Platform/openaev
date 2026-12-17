package io.openaev.executors;

import io.openaev.database.model.Agent;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.rest.exception.AgentException;
import java.util.List;
import java.util.Set;

/** Each executor launches one agent at a time, and can also launch all its agents at once. */
public abstract class ExecutorContextService {

  /** Launches the inject on one agent: called for each agent the batch launch did not take. */
  public abstract void launchExecutorSubprocess(
      Inject inject, Endpoint assetEndpoint, Agent agent, String token, String injectAuthorisation)
      throws AgentException;

  /** Launches the inject on all the agents at once. Returns the agents it took. */
  public List<Agent> launchBatchExecutorSubprocess(
      Inject inject,
      InjectStatus injectStatus,
      Set<Agent> agents,
      String token,
      String injectAuthorisation) {
    return List.of();
  }

  /**
   * Release the resources this context service owns, called when its executor integration stops. A
   * new context service is built on every start, so a resource kept here would outlive the
   * integration. Already scheduled dispatches still run; nothing new is accepted.
   */
  public void shutdown() {}
}
