package io.openaev.utils.fixtures;

import io.openaev.database.model.AsmSource;

public class AsmSourceFixture {
  public static AsmSource getDefaultAsmSource() {
    AsmSource source = new AsmSource();
    source.setName("Unit test ASM source");
    return source;
  }
}
