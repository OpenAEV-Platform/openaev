import { Button } from '@filigran/design-system';
import { CheckCircleOutlined, HighlightOffOutlined, PendingActionsOutlined } from '@mui/icons-material';
import { Alert, Box, Typography } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { type JSX, useEffect, useState } from 'react';
import { Link, useParams } from 'react-router';

import { fetchMe } from '../../../actions/Application';
import { fetchSimulationPlayerChallenges, validateChallenge } from '../../../actions/challenge-action';
import { fetchSimulationPlayerDocuments } from '../../../actions/Document';
import { type SimulationChallengesReaderHelper } from '../../../actions/helper';
import ChallengeCard from '../../../admin/components/common/challenges/ChallengeCard';
import ChallengesPreviewDocumentsList from '../../../admin/components/common/challenges/ChallengesPreviewDocumentsList';
import { FAILED, SUCCESS } from '../../../admin/components/common/injects/expectations/ExpectationUtils';
import ChallengeTryForm from '../../../admin/components/components/challenges/ChallengeTryForm';
import Dialog from '../../../components/common/dialog/Dialog';
import Empty from '../../../components/Empty';
import ExpandableMarkdown from '../../../components/ExpandableMarkdown';
import { useFormatter } from '../../../components/i18n';
import Loader from '../../../components/Loader';
import SimpleError from '../../../components/SimpleError';
import { useHelper } from '../../../store';
import {
  type ChallengeInformation,
  type ChallengeTryInput,
  type Exercise,
  type InjectExpectationResult,
  type SimulationChallengesReader,
} from '../../../utils/api-types';
import { useQueryParameter } from '../../../utils/Environment';
import { useAppDispatch } from '../../../utils/hooks';
import useSimulationPermissions from '../../../utils/permissions/useSimulationPermissions';

interface ValidateChallengeResult {
  result: string;
  entities?: { simulationchallengesreaders?: Record<string, SimulationChallengesReader> };
}

const NO_CATEGORY = 'null';

interface Props {
  exerciseId: Exercise['exercise_id'];
  userId: string | null;
}

const ChallengesPlayerContent = ({ exerciseId, userId }: Props) => {
  const theme = useTheme();
  const dispatch = useAppDispatch();
  const { t } = useFormatter();
  const [currentChallengeEntry, setCurrentChallengeEntry] = useState<ChallengeInformation | null>(null);
  const [submissionOutcome, setSubmissionOutcome] = useState<'success' | 'failure' | null>(null);
  const [loadStatus, setLoadStatus] = useState<'loading' | 'loaded' | 'failed'>('loading');
  const { challengesReader }: { challengesReader: SimulationChallengesReader } = useHelper(
    (helper: SimulationChallengesReaderHelper) => ({ challengesReader: helper.getSimulationChallengesReader(exerciseId) }),
  );

  const { exercise_information: exercise, exercise_challenges: challenges } = challengesReader ?? {};
  const {
    challenge_detail: currentChallenge,
    challenge_expectation: currentExpectation,
    challenge_attempt: currentAttempt,
  } = currentChallengeEntry ?? {};
  // Pass the full exercise because the exercise is never loaded in the store at this point
  const permissions = useSimulationPermissions(exerciseId, exercise);

  const handleClose = () => {
    setCurrentChallengeEntry(null);
    setSubmissionOutcome(null);
  };

  useEffect(() => {
    let active = true;
    dispatch(fetchMe());
    dispatch(fetchSimulationPlayerChallenges(exerciseId, userId)).then(
      () => {
        if (active) setLoadStatus('loaded');
      },
      () => {
        if (active) setLoadStatus('failed');
      },
    );
    dispatch(fetchSimulationPlayerDocuments(exerciseId, userId));
    return () => {
      active = false;
    };
  }, [dispatch, exerciseId, userId]);

  const submit = (challengeId: string | undefined, data: ChallengeTryInput) => {
    if (!challengeId) {
      return;
    }
    dispatch(validateChallenge(exerciseId, challengeId, userId, data)).then(
      (response: ValidateChallengeResult) => {
        const challengeEntries = response.entities?.simulationchallengesreaders?.[response.result]?.exercise_challenges ?? [];
        const updatedEntry = challengeEntries.find(entry => entry.challenge_detail?.challenge_id === challengeId);
        if (updatedEntry) {
          setCurrentChallengeEntry(updatedEntry);
        }
        const answered = updatedEntry?.challenge_expectation?.inject_expectation_results?.find(r => r.result != null);
        setSubmissionOutcome(answered?.result === SUCCESS ? 'success' : 'failure');
      },
    );
  };

  // Result
  const resultList = currentExpectation?.inject_expectation_results ?? [];
  const answeredResults = resultList.filter(r => r.result != null);

  const hasResult = () => answeredResults.length > 0 || submissionOutcome !== null;
  const validResult = () => answeredResults.some(r => r.result === SUCCESS);
  const invalidResult = () => answeredResults.some(r => r.result === FAILED) || submissionOutcome === 'failure';
  const maxAttemptsExceeded = () => !!currentChallenge?.challenge_max_attempts && (currentAttempt ?? 0) >= currentChallenge.challenge_max_attempts;

  if (loadStatus === 'failed') {
    return (
      <div style={{ padding: theme.spacing(2) }}>
        <SimpleError />
      </div>
    );
  }
  if (loadStatus === 'loading' || !exercise) {
    return <Loader />;
  }

  const challengesByCategory = (challenges ?? []).reduce<Record<string, ChallengeInformation[]>>((acc, challengeEntry) => {
    const category = challengeEntry.challenge_detail?.challenge_category || NO_CATEGORY;
    acc[category] = acc[category] ?? [];
    acc[category].push(challengeEntry);
    return acc;
  }, {});

  const challengeStatus: (result: InjectExpectationResult | undefined) => ({
    color: 'inherit' | 'success' | 'error';
    icon: JSX.Element;
  }) = (result: InjectExpectationResult | undefined) => {
    if (result?.result == null) {
      return {
        color: 'inherit',
        icon: <PendingActionsOutlined fontSize="large" />,
      };
    } else if (result.result === SUCCESS) {
      return {
        color: 'success',
        icon: <CheckCircleOutlined fontSize="large" />,
      };
    } else {
      return {
        color: 'error',
        icon: <HighlightOffOutlined fontSize="large" />,
      };
    }
  };

  return (
    <div style={{
      position: 'relative',
      flexGrow: 1,
      padding: theme.spacing(2),
    }}
    >
      {permissions.isLoggedIn && permissions.canAccess && (
        <>
          <Button
            asChild
            priority="secondary"
            style={{
              position: 'absolute',
              top: theme.spacing(2),
              right: theme.spacing(2),
            }}
          >
            <Link to={`/admin/simulations/${exerciseId}/challenges`}>
              {t('Switch to preview mode')}
            </Link>
          </Button>
          <Button
            asChild
            priority="secondary"
            style={{
              position: 'absolute',
              top: theme.spacing(2),
              left: theme.spacing(2),
            }}
          >
            <Link to={`/admin/simulations/${exerciseId}/definition`}>
              {t('Back to administration')}
            </Link>
          </Button>
        </>
      )}
      <div style={{
        margin: '0 auto',
        width: '90%',
      }}
      >
        <div style={{
          margin: '0 auto',
          textAlign: 'center',
        }}
        >
          <img
            src={theme.logo}
            alt="logo"
            style={{
              width: 100,
              marginBottom: theme.spacing(1),
            }}
          />
        </div>
        <Typography
          variant="h1"
          style={{
            textAlign: 'center',
            fontSize: 40,
          }}
        >
          {exercise.name}
        </Typography>
        <Typography variant="h2" style={{ textAlign: 'center' }}>
          {exercise.description}
        </Typography>
        {(challenges ?? []).length === 0 && (
          <div style={{ marginTop: theme.spacing(19) }}>
            <Empty message={t('No challenge in this simulation yet.')} />
          </div>
        )}
        {Object.entries(challengesByCategory).map(([category, categoryChallenges]) => (
          <div key={category}>
            <Typography
              variant="h1"
              style={{
                marginTop: theme.spacing(5),
                marginBottom: theme.spacing(3),
              }}
            >
              {category !== NO_CATEGORY ? category : t('No category')}
            </Typography>
            <div style={{
              display: 'grid',
              gridTemplateColumns: '1fr 1fr 1fr',
              gap: theme.spacing(3),
            }}
            >
              {categoryChallenges.map((challengeEntry) => {
                const challenge = challengeEntry.challenge_detail;
                if (!challenge) {
                  return null;
                }
                const status = challengeStatus(
                  challengeEntry.challenge_expectation?.inject_expectation_results?.[0],
                );
                return (
                  <ChallengeCard
                    key={challenge.challenge_id}
                    challenge={challenge}
                    attempt={challengeEntry.challenge_attempt ?? 0}
                    onClick={() => {
                      setCurrentChallengeEntry(challengeEntry);
                    }}
                    clickable
                    actionHeader={(
                      <Box
                        component="span"
                        sx={{
                          display: 'inline-flex',
                          p: 1.5,
                          color: `${status.color}.main`,
                        }}
                      >
                        {status.icon}
                      </Box>
                    )}
                  />
                );
              })}

            </div>
          </div>
        ))}
      </div>
      <Dialog
        open={currentChallengeEntry !== null}
        handleClose={handleClose}
        maxWidth="md"
        title={currentChallenge?.challenge_name}
      >
        <>
          <ExpandableMarkdown source={currentChallenge?.challenge_content} limit={5000} />
          {(currentChallenge?.challenge_documents ?? []).length > 0 && (
            <div>
              <Typography variant="h2" style={{ marginTop: theme.spacing(3) }}>
                {t('Documents')}
              </Typography>
              <ChallengesPreviewDocumentsList currentChallenge={currentChallenge ?? null} />
            </div>
          )}
          <Typography variant="h2" style={{ marginTop: theme.spacing(3) }}>
            {t('Results')}
          </Typography>
          {hasResult() && (
            <div>
              {validResult() && (
                <Alert severity="success">
                  {t('Flag is correct! It has been successfully submitted.')}
                </Alert>
              )}
              {invalidResult() && (
                <Alert severity="error" onClose={() => setSubmissionOutcome(null)}>
                  {t('Flag is not correct! Try again...')}
                  {maxAttemptsExceeded() && (
                    <>
                      <br />
                      {t('Max attempts exceeded.')}
                    </>
                  )}
                </Alert>
              )}
              <div style={{
                float: 'right',
                marginTop: theme.spacing(2),
              }}
              >
                <Button type="button" priority="secondary" onClick={handleClose} style={{ marginRight: theme.spacing(1) }}>
                  {t('Close')}
                </Button>
              </div>
            </div>
          )}
          {maxAttemptsExceeded() && !hasResult() && (
            <Alert severity="error">{t('Max attempts exceeded.')}</Alert>
          )}
          {!maxAttemptsExceeded() && !hasResult() && (
            <ChallengeTryForm
              onSubmit={data => submit(currentChallenge?.challenge_id, data)}
              handleClose={handleClose}
            />
          )}
        </>
      </Dialog>
    </div>
  );
};

const ChallengesPlayer = () => {
  const [userId] = useQueryParameter(['user']);
  const { exerciseId } = useParams() as { exerciseId: Exercise['exercise_id'] };
  return <ChallengesPlayerContent key={`${exerciseId}:${userId}`} exerciseId={exerciseId} userId={userId} />;
};

export default ChallengesPlayer;
