package io.openaev.api.roles;

import io.openaev.api.roles.dto.ServiceAccountOutput;
import io.openaev.database.raw.RawServiceAccount;

public class ServiceAccountMapper {

  private ServiceAccountMapper() {}

  public static ServiceAccountOutput toOutput(RawServiceAccount account) {
    return new ServiceAccountOutput(
        account.getId(),
        account.getEmail(),
        account.getFirstname(),
        account.getLastname(),
        account.getType());
  }
}
