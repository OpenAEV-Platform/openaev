package io.openaev.executors;

import com.rabbitmq.client.ShutdownSignalException;
import java.io.UncheckedIOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.TransactionException;

/**
 * Writes an error trace on the agent of an inject when its payload was not sent, or a waiting trace
 * when it is late. When saving fails for a moment, it tries again later.
 */
@Slf4j
@RequiredArgsConstructor
class ErrorTraceWriter {

  private static final int MAX_ATTEMPTS = 15;

  record InjectAgent(String tenantId, String injectId, String agentId) {}

  private final BatchExecutorContextService<?> edr;
  private final ActionQueue<?> queue;

  void write(InjectAgent injectAgent, String message) {
    save(injectAgent, message, true, 1);
  }

  // Does not end the agent: it says why its payload is not sent yet.
  void writeWaiting(InjectAgent injectAgent, String message) {
    save(injectAgent, message, false, 1);
  }

  private void save(InjectAgent injectAgent, String message, boolean error, int attempt) {
    try {
      if (error) {
        edr.executorService()
            .saveErrorTrace(
                injectAgent.tenantId(), injectAgent.injectId(), injectAgent.agentId(), message);
      } else {
        edr.executorService()
            .saveWaitingTrace(
                injectAgent.tenantId(), injectAgent.injectId(), injectAgent.agentId(), message);
      }
    } catch (RuntimeException e) {
      if (isTemporary(e) && attempt < MAX_ATTEMPTS) {
        log.warn(
            "Could not write the error trace of agent {}, retry {}/{} in {}s: {}",
            injectAgent.agentId(),
            attempt,
            MAX_ATTEMPTS - 1,
            edr.retryDelay().toSeconds(),
            e.getMessage());
        queue.schedule(() -> save(injectAgent, message, error, attempt + 1), edr.retryDelay());
        return;
      }
      log.error(
          "Could not write the error trace on inject {} for agent {}",
          injectAgent.injectId(),
          injectAgent.agentId(),
          e);
    }
  }

  // A database, transaction or queue outage passes; an inject that already ended does not.
  private static boolean isTemporary(RuntimeException e) {
    if (e instanceof DataIntegrityViolationException) {
      return false;
    }
    return e instanceof DataAccessException
        || e instanceof TransactionException
        || e instanceof ShutdownSignalException
        || e instanceof UncheckedIOException;
  }
}
