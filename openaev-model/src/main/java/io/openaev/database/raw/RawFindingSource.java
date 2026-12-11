package io.openaev.database.raw;

/** An injector that detected a finding, read without loading the injects of its occurrences. */
public interface RawFindingSource {

  String getFindingId();

  String getInjectorId();

  String getInjectorName();

  String getInjectorType();
}
