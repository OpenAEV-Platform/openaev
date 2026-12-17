package io.openaev.service.comcheck;

import static java.time.Instant.now;

import io.openaev.context.TxCtx;
import io.openaev.database.model.Comcheck;
import io.openaev.database.model.ComcheckStatus;
import io.openaev.database.repository.ComcheckRepository;
import io.openaev.database.repository.ComcheckStatusRepository;
import io.openaev.rest.exception.ConflictException;
import io.openaev.rest.exception.ElementNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The answer of a player to a comcheck, recorded in one transaction. The public route resolves the
 * tenant of the status first, in a scope of its own that ends before this transaction opens, so a
 * request holds one connection at a time.
 */
@Service
@RequiredArgsConstructor
public class ComcheckAnswerService {

  /** The reasons of the 409 the public route answers, shown to the player as they are. */
  public static final String ALREADY_ANSWERED = "This communication check is already answered.";

  public static final String CLOSED = "This communication check is closed.";

  private final ComcheckRepository comcheckRepository;
  private final ComcheckStatusRepository comcheckStatusRepository;

  @Transactional(rollbackFor = Exception.class)
  public ComcheckStatus answer(TxCtx ctx, String comcheckStatusId) {
    ComcheckStatus comcheckStatus =
        comcheckStatusRepository
            .findById(comcheckStatusId)
            .orElseThrow(ElementNotFoundException::new);
    // A link opened again must neither fail nor move the date of the first answer.
    if (comcheckStatus.getReceiveDate().isPresent()) {
      throw new ConflictException(ALREADY_ANSWERED);
    }
    Comcheck comcheck = comcheckStatus.getComcheck();
    if (!comcheck.getState().equals(Comcheck.COMCHECK_STATUS.RUNNING)) {
      throw new ConflictException(CLOSED);
    }
    comcheckStatus.setReceiveDate(now());
    ComcheckStatus status = comcheckStatusRepository.save(comcheckStatus);
    boolean finishedComcheck =
        comcheck.getComcheckStatus().stream()
            .noneMatch(st -> st.getState().equals(ComcheckStatus.CHECK_STATUS.RUNNING));
    if (finishedComcheck) {
      comcheck.setState(Comcheck.COMCHECK_STATUS.FINISHED);
      comcheckRepository.save(comcheck);
    }
    return status;
  }
}
