import { Button, Checkbox, IconButton, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { PlayArrowOutlined, SettingsOutlined, Stop, StopCircleOutlined, TrackChangesOutlined, UpdateOutlined } from '@mui/icons-material';
import { Alert, Dialog, DialogActions, DialogContent, DialogContentText } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router';

import { fetchMe } from '../../../../actions/Application';
import {
  createAtomicTestingLabRun,
  dismissAtomicTestingExpectationsDrift,
  fetchAtomicTestingExpectationsDrift,
  fetchInjectResultOverviewOutput,
  launchAtomicTesting,
  realignAtomicTestingExpectations,
  relaunchAtomicTesting,
  stopAtomicTesting,
  updateAtomicTestingRecurrence,
} from '../../../../actions/atomic_testings/atomic-testing-actions';
import { useFormatter } from '../../../../components/i18n';
import type { ExpectationsDriftOutput, InjectResultOverviewOutput, LabRunOutput } from '../../../../utils/api-types';
import { useAppDispatch } from '../../../../utils/hooks';
import useEnterpriseEdition from '../../../../utils/hooks/useEnterpriseEdition';
import { type Cron } from '../../../../utils/period/Cron';
import { useAbility } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import { isFeatureEnabled } from '../../../../utils/utils';
import ExpectationsDriftIndicator from '../../common/injects/expectations/ExpectationsDriftIndicator';
import SchedulingDialog from '../../common/scheduling/SchedulingDialog';
import EntityReportsPanel from '../../reporting/EntityReportsPanel';
import AtomicTestingPopover from './AtomicTestingPopover';
import AtomicTestingRunOnChoice from './AtomicTestingRunOnChoice';
import AtomicTestingUpdate from './AtomicTestingUpdate';
import useLabRunChoice from './useLabRunChoice';

interface Props {
  injectResultOverview: InjectResultOverviewOutput;
  setInjectResultOverview: (injectResultOverviewOutput: InjectResultOverviewOutput) => void;
  // A lab run is preparing the VMs this copy will target: nothing to configure or launch meanwhile.
  labPreparing: boolean;
}
const AtomicTestingHeaderActions = ({ injectResultOverview, setInjectResultOverview, labPreparing }: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const navigate = useNavigate();
  const ability = useAbility();
  const { setEEFeatureDetectedInfo } = useEnterpriseEdition();
  const dispatch = useAppDispatch();
  const hasAbility = ability.can(ACTIONS.ACCESS, SUBJECTS.ASSESSMENT) || ability.can(ACTIONS.ACCESS, SUBJECTS.RESOURCE, injectResultOverview.inject_id);
  const canManage = ability.can(ACTIONS.MANAGE, SUBJECTS.ASSESSMENT) || ability.can(ACTIONS.MANAGE, SUBJECTS.RESOURCE, injectResultOverview.inject_id);
  // LAB preview feature: the launch and relaunch dialog offers to run on lab or
  // disposable VMs; without the flag, the dialog is the one of today.
  const isLabEnabled = isFeatureEnabled('LAB');
  const payloadPlatforms = injectResultOverview.inject_injector_contract?.injector_contract_platforms ?? [];
  const labRunChoice = useLabRunChoice(injectResultOverview.inject_id, payloadPlatforms);

  const [edition, setEdition] = useState(false);
  const [openDialog, setOpenDialog] = useState(false);
  const [openScheduling, setOpenScheduling] = useState(false);
  const [canLaunch, setCanLaunch] = useState(true);
  const [expectationsDrift, setExpectationsDrift] = useState<ExpectationsDriftOutput | null>(null);
  // Relaunching a drifted atomic testing without realigning replays the outdated
  // expectations forever - hence realign is opt-out (checked by default).
  const [realignOnRelaunch, setRealignOnRelaunch] = useState(true);
  const [openStopDialog, setOpenStopDialog] = useState(false);
  const [stopping, setStopping] = useState(false);

  // Expectation drift between the injector contract template and the inject
  // content - recomputed when the atomic testing is updated.
  useEffect(() => {
    // A stale response from a previous atomic testing must not overwrite the
    // current one. simpleCall has already notified the user on failure, hence
    // the deliberately empty catch.
    let stale = false;
    fetchAtomicTestingExpectationsDrift(injectResultOverview.inject_id)
      .then((result: { data: ExpectationsDriftOutput }) => {
        if (!stale) setExpectationsDrift(result.data);
      })
      .catch(() => {});
    return () => {
      stale = true;
    };
  }, [injectResultOverview.inject_id, injectResultOverview.inject_updated_at]);

  const onRealignExpectations = async () => {
    await realignAtomicTestingExpectations(injectResultOverview.inject_id);
    const result = await fetchAtomicTestingExpectationsDrift(injectResultOverview.inject_id);
    setExpectationsDrift(result.data);
    await fetchInjectResultOverviewOutput(injectResultOverview.inject_id).then((overview: { data: InjectResultOverviewOutput }) => {
      setInjectResultOverview(overview.data);
    });
  };

  // Dismissal is persisted in database (shared between users); the endpoint
  // returns the refreshed drift report.
  const onDismissExpectations = async (dismissed: boolean) => {
    const result = await dismissAtomicTestingExpectationsDrift(injectResultOverview.inject_id, dismissed);
    setExpectationsDrift(result.data);
  };

  // Recurring scheduling (mirrors scenario scheduling): the backend relaunches
  // the atomic testing on each occurrence via the minutely job.
  const isScheduled = !!injectResultOverview.inject_recurrence;
  const scheduleEnded = !!injectResultOverview.inject_recurrence_end
    && new Date(injectResultOverview.inject_recurrence_end).getTime() < Date.now();

  const onSubmitScheduling = (cron: Cron, start: string, end?: string) => {
    updateAtomicTestingRecurrence(injectResultOverview.inject_id, {
      inject_recurrence: cron.toCronExpression(),
      inject_recurrence_start: start,
      inject_recurrence_end: end,
    }).then((result: { data: InjectResultOverviewOutput }) => {
      setInjectResultOverview(result.data);
    });
    setOpenScheduling(false);
  };

  const stopScheduling = () => {
    updateAtomicTestingRecurrence(injectResultOverview.inject_id, {}).then((result: { data: InjectResultOverviewOutput }) => {
      setInjectResultOverview(result.data);
    });
  };

  // Handlers
  const handleCloseDialog = () => setOpenDialog(false);
  const handleCanLaunch = () => setCanLaunch(true);
  const handleCannotLaunch = () => setCanLaunch(false);
  const handleOpenDialog = () => {
    setRealignOnRelaunch(true);
    labRunChoice.reset();
    setOpenDialog(true);
  };
  const handleOpenEdit = () => setEdition(true);
  const handleCloseEdit = () => setEdition(false);

  const submitLaunch = async () => {
    handleCloseDialog();
    handleCannotLaunch();
    if (injectResultOverview?.inject_id) {
      await launchAtomicTesting(injectResultOverview.inject_id).then((result: { data: InjectResultOverviewOutput }) => {
        setInjectResultOverview(result.data);
      }).catch((error) => {
        // NOTE: The parsing below depends on the current backend error message format.
        // If the backend message for LICENSE_RESTRICTION changes, this logic may need
        // to be updated to match the new format.
        if (error?.message === 'LICENSE_RESTRICTION') {
          const startMessage = 'Some asset will be executed through ';
          const rawMessage = error?.errors?.children?.message?.errors?.[0];
          if (typeof rawMessage === 'string' && rawMessage.startsWith(startMessage)) {
            const executors = rawMessage
              .slice(startMessage.length)
              .split(' and ')
              .join(` ${t('and')} `);
            setEEFeatureDetectedInfo(
              t('some injects will be executed through {executors} agents.', { executors }),
            );
          }
        }
      });
    }
    handleCanLaunch();
  };

  const submitRelaunch = async () => {
    handleCloseDialog();
    handleCannotLaunch();
    try {
      if (injectResultOverview?.inject_id) {
        // Relaunch duplicates the inject content before deleting the old one:
        // realigning first makes the new atomic testing inherit the current
        // threat arsenal expectations instead of carrying the drifted ones over.
        if (canManage && expectationsDrift?.drift_detected && realignOnRelaunch) {
          await realignAtomicTestingExpectations(injectResultOverview.inject_id);
        }
        await relaunchAtomicTesting(injectResultOverview.inject_id).then((result) => {
          dispatch(fetchMe()).then(() => {
            navigate(`/admin/atomic_testings/${result.data.inject_id}`);
          });
        });
      }
    } catch {
      // The API layer already notified the user (simplePostCall rethrows after
      // notifying); abort the relaunch and let them retry.
    } finally {
      handleCanLaunch();
    }
  };

  // Lab run (LAB preview feature): the backend runs a copy of the atomic testing
  // on the lab VMs (relaunch also deletes the previous results, like relaunch
  // today), then the user lands on the copy.
  const submitLabRun = async (relaunch: boolean) => {
    handleCloseDialog();
    handleCannotLaunch();
    try {
      if (relaunch && canManage && expectationsDrift?.drift_detected && realignOnRelaunch) {
        await realignAtomicTestingExpectations(injectResultOverview.inject_id);
      }
      const result: { data: LabRunOutput } = await createAtomicTestingLabRun(injectResultOverview.inject_id, labRunChoice.toInput(relaunch));
      await dispatch(fetchMe());
      navigate(`/admin/atomic_testings/${result.data.lab_run_inject}`);
    } catch {
      // The API layer already notified the user with the backend message
      // (quota full, lab VM busy or not matching the payload).
    } finally {
      handleCanLaunch();
    }
  };

  // A queued, executing or pending atomic testing can be stopped by whoever may
  // launch it: the backend withdraws the agent jobs and ends it in error.
  const isRunning = ['QUEUING', 'EXECUTING', 'PENDING'].includes(injectResultOverview.inject_status?.status_name ?? '');
  const hasLaunchAbilityOnHeader = ability.can(ACTIONS.LAUNCH, SUBJECTS.ASSESSMENT) || ability.can(ACTIONS.LAUNCH, SUBJECTS.RESOURCE, injectResultOverview.inject_id);

  const submitStop = async () => {
    setOpenStopDialog(false);
    setStopping(true);
    try {
      const result: { data: InjectResultOverviewOutput } = await stopAtomicTesting(injectResultOverview.inject_id);
      setInjectResultOverview(result.data);
    } catch {
      // The API layer already notified the user (simplePostCall rethrows after
      // notifying), for instance when the run ended meanwhile.
    } finally {
      setStopping(false);
    }
  };

  function getActionButton(injectResultOverviewOutput: InjectResultOverviewOutput) {
    if (!injectResultOverviewOutput.inject_injector_contract || labPreparing) return null;

    const hasManageAbility = ability.can(ACTIONS.MANAGE, SUBJECTS.ASSESSMENT) || ability.can(ACTIONS.MANAGE, SUBJECTS.RESOURCE, injectResultOverview.inject_id);
    const hasLaunchAbility = ability.can(ACTIONS.LAUNCH, SUBJECTS.ASSESSMENT) || ability.can(ACTIONS.LAUNCH, SUBJECTS.RESOURCE, injectResultOverview.inject_id);
    if (injectResultOverviewOutput.inject_ready && hasLaunchAbility) {
      const launchOrRelaunchKey = !injectResultOverviewOutput.inject_status?.status_id ? 'Launch now' : 'Relaunch now';
      return (
        <Button type="button" startIcon={<PlayArrowOutlined fontSize="small" />} onClick={handleOpenDialog} disabled={!canLaunch} style={{ whiteSpace: 'nowrap' }}>
          {t(launchOrRelaunchKey)}
        </Button>
      );
    } else if (hasManageAbility) {
      return (
        <>
          <Button type="button" variant="destructive" priority="secondary" startIcon={<SettingsOutlined fontSize="small" />} onClick={handleOpenEdit}>
            {t('Configure')}
          </Button>
          <AtomicTestingUpdate open={edition} handleClose={handleCloseEdit} atomic={injectResultOverviewOutput} />
        </>
      );
    } else {
      return null;
    }
  }

  function getDialog(injectResultOverviewOutput: InjectResultOverviewOutput) {
    const isLaunch = injectResultOverviewOutput.inject_ready && !injectResultOverviewOutput.inject_status?.status_id;
    const isLabRun = isLabEnabled && labRunChoice.runOn !== 'REAL_ASSETS';
    let onConfirm = isLaunch ? submitLaunch : submitRelaunch;
    if (isLabRun) {
      onConfirm = () => submitLabRun(!isLaunch);
    }
    return (
      <Dialog open={openDialog} onClose={handleCloseDialog} fullWidth={isLabEnabled} slotProps={{ paper: { elevation: 1 } }}>
        <DialogContent>
          <DialogContentText>
            {injectResultOverviewOutput.inject_ready && !injectResultOverviewOutput.inject_status?.status_id
              ? t('Do you want to launch this atomic testing: {title}?', { title: injectResultOverviewOutput.inject_title })
              : t('Do you want to relaunch this atomic testing: {title}?', { title: injectResultOverviewOutput.inject_title })}
          </DialogContentText>
          {injectResultOverviewOutput.inject_ready && injectResultOverviewOutput.inject_status?.status_id && (
            <Alert severity="warning" style={{ marginTop: theme.spacing(2) }}>
              {t('This atomic testing and its previous results will be deleted')}
            </Alert>
          )}
          {injectResultOverviewOutput.inject_ready && injectResultOverviewOutput.inject_status?.status_id
            && canManage && expectationsDrift?.drift_detected && (
            <Alert
              severity="warning"
              icon={<TrackChangesOutlined fontSize="inherit" />}
              style={{ marginTop: theme.spacing(1) }}
            >
              {t('The expectations of this atomic testing no longer match the validation requirements defined by its action.')}
              <div style={{ marginTop: theme.spacing(0.5) }}>
                <Checkbox
                  checked={realignOnRelaunch}
                  onCheckedChange={checked => setRealignOnRelaunch(checked === true)}
                  label={t('Realign expectations to the current action before relaunching')}
                />
              </div>
            </Alert>
          )}
          {isLabEnabled && (
            <AtomicTestingRunOnChoice
              choice={labRunChoice}
              payloadPlatforms={payloadPlatforms}
            />
          )}
        </DialogContent>
        <DialogActions>
          <Button type="button" priority="secondary" onClick={handleCloseDialog}>{t('Cancel')}</Button>
          <Button
            type="button"
            disabled={isLabEnabled && !labRunChoice.ready}
            onClick={onConfirm}
          >
            {t('Confirm')}
          </Button>
        </DialogActions>
      </Dialog>
    );
  }

  return (
    <>
      {/* Rendered inside the DetailHero action cluster, which provides the
          flex layout, the gap and the 32px control normalization. */}
      {/* Expectation drift warning - self-hides when aligned or dismissed. */}
      {canManage && (
        <ExpectationsDriftIndicator
          drift={expectationsDrift}
          variant="atomic"
          onRealign={onRealignExpectations}
          onDismiss={onDismissExpectations}
          placement="warning"
        />
      )}
      {/* Entity-scoped reports - self-hides without the reporting access
          capability. */}
      <EntityReportsPanel
        contextType="ATOMIC_TESTING"
        contextId={injectResultOverview.inject_id}
        entityName={injectResultOverview.inject_title}
      />
      {canManage && (
        <Tooltip>
          <TooltipTrigger asChild>
            <IconButton
              icon={<UpdateOutlined fontSize="small" />}
              aria-label={t('Scheduling')}
              onClick={() => setOpenScheduling(true)}
              priority="tertiary"
              size="md"
            />
          </TooltipTrigger>
          <TooltipContent>{t('Scheduling')}</TooltipContent>
        </Tooltip>
      )}
      {/* Dismissed drift downgraded to a discreet icon within the compact icon
          cluster - the drift is acknowledged but still reviewable. */}
      {canManage && (
        <ExpectationsDriftIndicator
          drift={expectationsDrift}
          variant="atomic"
          onRealign={onRealignExpectations}
          onDismiss={onDismissExpectations}
          placement="dismissed"
        />
      )}
      {canManage && isScheduled && !scheduleEnded && (
        <Button type="button" priority="secondary" startIcon={<Stop fontSize="small" />} onClick={stopScheduling}>
          {t('Stop')}
        </Button>
      )}
      {/* The overflow menu precedes the launch button so the primary action
          closes the cluster. */}
      <AtomicTestingPopover
        atomic={injectResultOverview}
        actions={['Export', 'Update', 'Duplicate', 'Delete']}
        onDelete={() => navigate('/admin/atomic_testings')}
      />
      {hasLaunchAbilityOnHeader && isRunning && (
        <Button type="button" variant="destructive" priority="secondary" startIcon={<StopCircleOutlined fontSize="small" />} onClick={() => setOpenStopDialog(true)} disabled={stopping} style={{ whiteSpace: 'nowrap' }}>
          {t('Stop execution')}
        </Button>
      )}
      {hasAbility && getActionButton(injectResultOverview)}
      {getDialog(injectResultOverview)}
      <Dialog open={openStopDialog} onClose={() => setOpenStopDialog(false)} slotProps={{ paper: { elevation: 1 } }}>
        <DialogContent>
          <DialogContentText>
            {t('Do you want to stop this atomic testing: {title}?', { title: injectResultOverview.inject_title })}
          </DialogContentText>
          <Alert severity="warning" style={{ marginTop: theme.spacing(2) }}>
            {t('Agents will not receive its pending jobs and it will end in error. Commands an agent already started are not interrupted.')}
          </Alert>
        </DialogContent>
        <DialogActions>
          <Button type="button" priority="secondary" onClick={() => setOpenStopDialog(false)}>{t('Cancel')}</Button>
          <Button type="button" variant="destructive" onClick={submitStop}>{t('Stop execution')}</Button>
        </DialogActions>
      </Dialog>
      <SchedulingDialog
        open={openScheduling}
        onClose={() => setOpenScheduling(false)}
        initialValues={{
          recurrence: injectResultOverview.inject_recurrence,
          recurrenceStart: injectResultOverview.inject_recurrence_start,
          recurrenceEnd: injectResultOverview.inject_recurrence_end,
        }}
        onSubmit={onSubmitScheduling}
      />
    </>
  );
};

export default AtomicTestingHeaderActions;
