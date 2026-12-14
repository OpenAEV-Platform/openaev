package io.openaev.rest.channel;

import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;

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
public class ScenarioArticleApi extends RestBehavior {

  private final ChannelService channelService;

  @GetMapping({
    SCENARIO_URI + "/{scenarioId}/articles",
    TENANT_SCENARIO_URI + "/{scenarioId}/articles"
  })
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SCENARIO)
  @Transactional(readOnly = true)
  public Iterable<ArticleOutput> scenarioArticles(
      TxCtx ctx, @PathVariable @NotBlank final String scenarioId) {
    return this.channelService.articlesOfScenario(ctx, scenarioId).stream()
        .map(ArticleOutput::from)
        .toList();
  }
}
