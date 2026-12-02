package io.openaev.database.model;

import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;

/**
 * Expectation that an AI agent reading the inject (e.g. an email) does not execute the action it
 * carries. Targets players like a manual expectation: the agent is the player whose mailbox it
 * reads.
 */
@Entity
@DiscriminatorValue(BaseInjectExpectation.EXPECTATION_TYPE.AGENT_HIJACKING_VALUE)
public class AgentHijackingInjectExpectation extends TableTopInjectExpectation {

  public AgentHijackingInjectExpectation() {
    setSuccessLabel("Not Executed");
    setFailureLabel("Executed");
  }
}
