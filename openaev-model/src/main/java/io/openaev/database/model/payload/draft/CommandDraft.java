package io.openaev.database.model.payload.draft;

import io.openaev.database.model.Command;
import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@DiscriminatorValue(Command.COMMAND_TYPE)
public class CommandDraft extends PayloadDraft {

  @Column(name = "command_executor")
  @NotNull
  private String executor;

  @Column(name = "command_content")
  @NotNull
  private String content;
}
