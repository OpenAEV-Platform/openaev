package io.openaev.database.raw;

import io.openaev.database.model.UserType;

/** Projection of {@link io.openaev.database.repository.UserRepository#rawServiceAccountsOfRole} */
public interface RawServiceAccount {

  String getId();

  String getEmail();

  String getFirstname();

  String getLastname();

  UserType getType();
}
