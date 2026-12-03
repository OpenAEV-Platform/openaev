package io.openaev.injectors.challenge;

import static io.openaev.injectors.challenge.ChallengeContract.CHALLENGE_PUBLISH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.api.url_access_token.UrlAccessTokenService;
import io.openaev.database.model.Challenge;
import io.openaev.database.model.Execution;
import io.openaev.database.model.ExecutionTrace;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Injection;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.repository.ChallengeRepository;
import io.openaev.execution.ExecutableInject;
import io.openaev.executors.InjectorContext;
import io.openaev.injectors.challenge.model.ChallengeContent;
import io.openaev.injectors.email.service.EmailService;
import io.openaev.service.InjectExpectationService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("ChallengeExecutor")
class ChallengeExecutorTest {

  private final ChallengeRepository repository = mock(ChallengeRepository.class);
  private final InjectExpectationService injectExpectationService =
      mock(InjectExpectationService.class);
  private final ChallengeExecutor executor =
      new ChallengeExecutor(
          mock(InjectorContext.class),
          repository,
          mock(EmailService.class),
          injectExpectationService,
          mock(UrlAccessTokenService.class));

  @Test
  @DisplayName("Should fail the execution when the inject is outside a simulation")
  void given_challengeOutsideSimulation_should_failTheExecution() throws Exception {
    // -- ARRANGE --
    InjectorContract contract = new InjectorContract();
    contract.setId(CHALLENGE_PUBLISH);
    Inject inject = mock(Inject.class);
    when(inject.getInjectorContract()).thenReturn(Optional.of(contract));
    Injection injection = mock(Injection.class, CALLS_REAL_METHODS);
    when(injection.getInject()).thenReturn(inject);
    ExecutableInject executableInject = mock(ExecutableInject.class);
    when(executableInject.getInjection()).thenReturn(injection);
    ChallengeContent content = new ChallengeContent();
    content.setChallenges(List.of("id"));
    when(injectExpectationService.contentConvert(any(), any())).thenReturn(content);
    Challenge item = new Challenge();
    item.setName("name");
    when(repository.findAllById(any())).thenReturn(List.of(item));
    Execution execution = new Execution();

    // -- ACT --
    executor.process(execution, executableInject);

    // -- ASSERT --
    assertThat(execution.getTraces())
        .extracting(ExecutionTrace::getMessage)
        .contains("This inject can only be sent inside a simulation");
  }
}
