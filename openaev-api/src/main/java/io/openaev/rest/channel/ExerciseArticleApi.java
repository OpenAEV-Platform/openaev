package io.openaev.rest.channel;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;

import io.openaev.aop.AccessControl;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.channel.output.ArticleOutput;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.service.ChannelService;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class ExerciseArticleApi extends RestBehavior {

  private final ChannelService channelService;

  @GetMapping({
    EXERCISE_URI + "/{exerciseId}/articles",
    TENANT_EXERCISE_URI + "/{exerciseId}/articles"
  })
  @AccessControl(
      resourceId = "#exerciseId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  @Transactional(readOnly = true)
  public Iterable<ArticleOutput> exerciseArticles(
      TxCtx ctx, @PathVariable @NotBlank final String exerciseId) {
    return this.channelService.articlesOfSimulation(ctx, exerciseId).stream()
        .map(ArticleOutput::from)
        .toList();
  }
}
