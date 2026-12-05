package io.openaev.rest.channel;

import static io.openaev.injectors.channel.ChannelContract.CHANNEL_PUBLISH;
import static io.openaev.rest.channel.ChannelHelper.enrichArticleWithVirtualPublication;
import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;

import io.openaev.aop.AccessControl;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.Article;
import io.openaev.database.model.Inject;
import io.openaev.database.model.ResourceType;
import io.openaev.database.repository.ArticleRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.specification.ArticleSpecification;
import io.openaev.database.specification.InjectSpecification;
import io.openaev.rest.channel.output.ArticleOutput;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exercise.service.ExerciseService;
import io.openaev.rest.helper.RestBehavior;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class ExerciseArticleApi extends RestBehavior {

  private final ExerciseService exerciseService;
  private final InjectRepository injectRepository;
  private final ArticleRepository articleRepository;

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
    this.exerciseService
        .findByIdInScope(ctx, exerciseId)
        .orElseThrow(ElementNotFoundException::new);
    List<Inject> injects =
        this.injectRepository.findAll(
            InjectSpecification.fromSimulation(exerciseId)
                .and(InjectSpecification.fromContract(CHANNEL_PUBLISH)));
    List<Article> articles =
        this.articleRepository.findAll(ArticleSpecification.fromExercise(exerciseId));
    return enrichArticleWithVirtualPublication(injects, articles, this.mapper).stream()
        .map(ArticleOutput::from)
        .toList();
  }
}
