package io.openaev.service;

import static java.util.stream.Collectors.toSet;

import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.rest.channel.model.VirtualArticle;
import io.openaev.rest.document.DocumentService;
import io.openaev.security.error.AuthenticationError;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The documents of the player pages of a simulation or a scenario, one set for the list and the
 * download. A caller who reads the simulation or the scenario as the observer routes decide it gets
 * the documents of every article and challenge. A player gets the documents of the content
 * published to them: the articles the channel view shows and the challenges the challenge view
 * shows. The logos of the channels belong to both sets, as the channel view shows every channel.
 */
@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class PlayerDocumentService {

  private final DocumentService documentService;
  private final ChannelService channelService;
  private final ChallengeService challengeService;
  private final PlayerAccessService playerAccessService;

  // -- LIST --

  /**
   * @throws AuthenticationError when an anonymous caller is not a player of the simulation
   * @throws org.springframework.web.server.ResponseStatusException with a 403 when a logged-in
   *     caller neither reads the simulation as the observer routes decide it nor plays it
   */
  @Transactional(readOnly = true)
  public List<Document> getSimulationDocuments(TxCtx ctx, Exercise exercise, User user)
      throws AuthenticationError {
    playerAccessService.requireAccess(ctx, exercise, user);
    if (playerAccessService.canRead(ctx, exercise, user)) {
      return getEveryDocument(exercise.getArticles(), exercise.getInjects());
    }
    return getPublishedDocuments(
        exercise.getArticles(),
        exercise.getInjects(),
        challengeService.getPublishedChallenges(exercise, user));
  }

  /**
   * @throws AuthenticationError when an anonymous caller is not a player of the scenario
   * @throws org.springframework.web.server.ResponseStatusException with a 403 when a logged-in
   *     caller neither reads the scenario as the observer routes decide it nor plays it
   */
  @Transactional(readOnly = true)
  public List<Document> getScenarioDocuments(TxCtx ctx, Scenario scenario, User user)
      throws AuthenticationError {
    playerAccessService.requireAccess(ctx, scenario, user);
    if (playerAccessService.canRead(ctx, scenario, user)) {
      return getEveryDocument(scenario.getArticles(), scenario.getInjects());
    }
    // A scenario runs no inject, so it holds no challenge expectation: no challenge is published.
    return getPublishedDocuments(scenario.getArticles(), scenario.getInjects(), List.of());
  }

  private List<Document> getEveryDocument(List<Article> articles, List<Inject> injects) {
    return documentService.getPlayerDocuments(
        getChannels(articles), articles, challengeService.getInjectsChallenges(injects));
  }

  private List<Document> getPublishedDocuments(
      List<Article> articles, List<Inject> injects, Iterable<Challenge> challenges) {
    Set<String> published =
        channelService.getPublishedArticles(injects).stream()
            .map(VirtualArticle::id)
            .collect(toSet());
    List<Article> publishedArticles =
        articles.stream().filter(article -> published.contains(article.getId())).toList();
    return documentService.getPlayerDocuments(getChannels(articles), publishedArticles, challenges);
  }

  private static List<Channel> getChannels(List<Article> articles) {
    return articles.stream().map(Article::getChannel).toList();
  }
}
