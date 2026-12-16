package io.openaev.database.model.payload.draft;

import io.hypersistence.utils.hibernate.type.array.StringArrayType;
import io.hypersistence.utils.hibernate.type.json.JsonType;
import io.openaev.database.model.AiAttack;
import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.validation.constraints.NotNull;
import java.util.HashMap;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.Type;

@Getter
@Setter
@Entity
@DiscriminatorValue(AiAttack.AI_ATTACK_TYPE)
public class AiAttackDraft extends PayloadDraft {

  @Column(name = "ai_attack_engine")
  @Enumerated(EnumType.STRING)
  @NotNull
  private AiAttack.AI_ATTACK_ENGINE engine = AiAttack.AI_ATTACK_ENGINE.NATIVE;

  @Column(name = "ai_attack_category")
  private String category;

  @Column(name = "ai_attack_content")
  private String content;

  @Type(JsonType.class)
  @Column(name = "ai_attack_multi_turn", columnDefinition = "jsonb")
  private Map<String, Object> multiTurn = new HashMap<>();

  @Type(StringArrayType.class)
  @Column(name = "ai_attack_converters", columnDefinition = "text[]")
  private String[] converters = new String[0];

  @Type(JsonType.class)
  @Column(name = "ai_attack_success_detector", columnDefinition = "jsonb")
  private Map<String, Object> successDetector = new HashMap<>();
}
