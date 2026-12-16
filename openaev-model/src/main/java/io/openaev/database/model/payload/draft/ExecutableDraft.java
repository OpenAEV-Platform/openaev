package io.openaev.database.model.payload.draft;

import io.openaev.database.model.Document;
import io.openaev.database.model.Executable;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@DiscriminatorValue(Executable.EXECUTABLE_TYPE)
public class ExecutableDraft extends PayloadDraft {

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "executable_file")
  @NotNull
  private Document executableFile;
}
