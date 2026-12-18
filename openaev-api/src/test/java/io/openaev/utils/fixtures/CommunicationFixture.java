package io.openaev.utils.fixtures;

import io.openaev.database.model.Communication;
import io.openaev.database.model.Inject;
import java.util.UUID;

public class CommunicationFixture {

  public static Communication createDefaultCommunication(final Inject inject) {
    Communication communication = new Communication();
    communication.setIdentifier(UUID.randomUUID().toString());
    communication.setInject(inject);
    communication.setFrom("participant@example.com");
    communication.setTo("inject@example.com");
    return communication;
  }
}
