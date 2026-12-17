import { Alert, AlertTitle } from '@mui/material';
import { type FunctionComponent, lazy, Suspense, useEffect, useMemo, useRef, useState } from 'react';
import { Navigate, Route, Routes, useLocation, useParams } from 'react-router';

import { type AutonomousEvent, type AutonomousRun } from '../../../../actions/autonomous/autonomous-types';
import { fetchExercise } from '../../../../actions/Exercise';
import { fetchScenarioFromSimulation } from '../../../../actions/exercises/exercise-action';
import { type ExercisesHelper } from '../../../../actions/exercises/exercise-helper';
import { STICKY_RAIL_GUTTER } from '../../../../components/common/menu/RightMenu';
import { errorWrapper } from '../../../../components/Error';
import { useFormatter } from '../../../../components/i18n';
import Loader from '../../../../components/Loader';
import NotFound from '../../../../components/NotFound';
import { useHelper } from '../../../../store';
import { type Exercise as ExerciseType, type SimulationDetails } from '../../../../utils/api-types';
import { useAppDispatch } from '../../../../utils/hooks';
import useDataLoader from '../../../../utils/hooks/useDataLoader';
import { useAbility } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, INHERITED_CONTEXT, SUBJECTS } from '../../../../utils/permissions/types';
import useSimulationPermissions from '../../../../utils/permissions/useSimulationPermissions';
import { AutonomousContext } from '../../autonomous/AutonomousContext';
import AutonomousOverview from '../../autonomous/AutonomousOverview';
import AutonomousReasoningPanel from '../../autonomous/AutonomousReasoningPanel';
import { isAutonomousRunActive } from '../../autonomous/autonomousStatus';
import useAutonomousPanelWidth from '../../autonomous/useAutonomousPanelWidth';
import useAutonomousRunForSimulation from '../../autonomous/useAutonomousRunForSimulation';
import { DocumentContext, type DocumentContextType, InjectContext, PermissionsContext, type PermissionsContextType } from '../../common/Context';
import EntityGraph from '../../graph/EntityGraph';
import SimulationShell from './SimulationShell';
import useInjectContextForExercise from './useInjectContextForExercise';

const Simulation = lazy(() => import('./overview/SimulationComponent'));
const SimulationStatistics = lazy(() => import('./analysis/SimulationAnalysis'));
const Lessons = lazy(() => import('./lessons/SimulationLessons'));
const SimulationFindings = lazy(() => import('./findings/SimulationFindings'));
const Injects = lazy(() => import('./injects/ExerciseInjects'));
const Tests = lazy(() => import('./tests/ExerciseTests'));
const ExecutionOverview = lazy(() => import('./timeline/ExecutionOverview'));
const Mails = lazy(() => import('./mails/Mails'));
const MailsInject = lazy(() => import('./mails/Inject'));
const Logs = lazy(() => import('./logs/Logs'));
const Chat = lazy(() => import('./chat/Chat'));
const Validations = lazy(() => import('./validation/Validations'));
const SimulationScope = lazy(() => import('./scope/SimulationScope'));
const SimulationLogic = lazy(() => import('./logic/SimulationLogic'));
const SimulationAttackPath = lazy(() => import('./attack_path/SimulationAttackPath'));

// The Animation area was renamed Execution: rewrite any legacy /animation/*
// deep link to its /execution/* equivalent, preserving the sub-path.
const AnimationToExecutionRedirect = () => {
  const location = useLocation();
  return <Navigate to={location.pathname.replace('/animation', '/execution')} replace />;
};

const IndexComponent: FunctionComponent<{
  exercise: SimulationDetails;
  autonomousRun: AutonomousRun | null;
  onAutonomousRunUpdate: (run: AutonomousRun) => void;
}> = ({ exercise, autonomousRun, onAutonomousRunUpdate }) => {
  const location = useLocation();
  const permissions = useSimulationPermissions(exercise.exercise_id, exercise);
  const ability = useAbility();
  // The Graph tab reads the graph routes, which need READ on assets (ACCESS_ASSETS).
  const canAccessAssets = ability.can(ACTIONS.ACCESS, SUBJECTS.ASSETS);
  const isAutonomous = !!autonomousRun;
  // Lifted so the overview shares the cockpit's stream instead of starting a second
  // full-from-cursor-0 poll of the same endpoint (#7472).
  const cockpitActive = isAutonomousRunActive(autonomousRun);
  const [cockpitTimeline, setCockpitTimeline] = useState<AutonomousEvent[]>([]);
  // Same identity-change rule as AutonomousReasoningPanel / the scenario cockpit: clear only on a
  // real run / simulation switch. A transient payload that momentarily lost its simulation id on
  // the SAME run must not blank the overview layer (it would receive sharedEvents=[] and not poll).
  const cockpitStreamKeyRef = useRef<string | null>(null);
  useEffect(() => {
    const runId = autonomousRun?.autonomous_run_id;
    const simulationId = autonomousRun?.autonomous_run_simulation_id;
    if (!runId) {
      cockpitStreamKeyRef.current = null;
      setCockpitTimeline([]);
      return;
    }
    const nextKey = `${runId}::${simulationId ?? ''}`;
    if (cockpitStreamKeyRef.current === nextKey) {
      return;
    }
    const previousRunId = cockpitStreamKeyRef.current?.split('::')[0];
    if (cockpitStreamKeyRef.current !== null && previousRunId === runId && !simulationId) {
      return;
    }
    cockpitStreamKeyRef.current = nextKey;
    setCockpitTimeline([]);
  }, [autonomousRun?.autonomous_run_id, autonomousRun?.autonomous_run_simulation_id]);
  // Resizable reasoning-panel width, shared with the content padding so the two stay in lockstep.
  const [panelWidth, setPanelWidth] = useAutonomousPanelWidth();
  // Attack path only exists for chained simulations (workflow-backed), never
  // for time-based ones: gate the route like the tab in SimulationShell.
  const hasWorkflow = !!exercise.exercise_workflow_id;
  // Stable context identities: these providers wrap the whole simulation subtree and a
  // new value each render forces every consumer (incl. the injects list) to re-render.
  const permissionsContext: PermissionsContextType = useMemo(() => ({
    permissions,
    inherited_context: INHERITED_CONTEXT.SIMULATION,
  }), [permissions]);
  const documentContext: DocumentContextType = useMemo(() => ({
    onInitDocument: () => ({
      document_tags: [],
      document_scenarios: [],
      document_exercises: exercise
        ? [{
            id: exercise.exercise_id,
            label: exercise.exercise_name,
          }]
        : [],
    }),
  }), [exercise?.exercise_id, exercise?.exercise_name]);

  // The autonomous reasoning panel is pinned to the whole page, so the page is
  // padded for it. The Execution rail only navigates that tab, so its gutter is
  // reserved around the routed content instead - the hero and the tab bar keep
  // the full width.
  const pagePaddingRight = isAutonomous ? panelWidth : 0;
  const executionPaddingRight = !isAutonomous && location.pathname.includes('/execution') ? STICKY_RAIL_GUTTER : 0;

  const autonomousContext = useMemo(() => ({ isAutonomous }), [isAutonomous]);

  return (
    <AutonomousContext.Provider value={autonomousContext}>
      <PermissionsContext.Provider value={permissionsContext}>
        <DocumentContext.Provider value={documentContext}>
          <div style={{ paddingRight: pagePaddingRight }}>
            <SimulationShell exercise={exercise} autonomousRun={autonomousRun} contentPaddingRight={executionPaddingRight}>
              <Suspense fallback={<Loader />}>
                <Routes>
                  {/* Overview swaps to the AI cockpit for autonomous runs. */}
                  <Route path="" element={isAutonomous ? <AutonomousOverview run={autonomousRun} sharedEvents={cockpitActive ? cockpitTimeline : undefined} /> : errorWrapper(Simulation)()} />
                  {/* Definition merged into the Injects authoring tab; redirect old links. */}
                  <Route path="definition" element={<Navigate to={`/admin/simulations/${exercise.exercise_id}/injects`} replace={true} />} />
                  <Route path="injects" element={errorWrapper(Injects)()} />
                  <Route path="tests/:statusId?" element={errorWrapper(Tests)()} />
                  <Route path="execution" element={<Navigate to="timeline" replace={true} />} />
                  <Route path="execution/timeline" element={errorWrapper(ExecutionOverview)()} />
                  <Route path="execution/mails" element={errorWrapper(Mails)()} />
                  <Route path="execution/mails/:injectId" element={errorWrapper(MailsInject)()} />
                  <Route path="execution/logs" element={errorWrapper(Logs)()} />
                  <Route path="execution/chat" element={errorWrapper(Chat)()} />
                  <Route path="execution/validations" element={errorWrapper(Validations)()} />
                  {/* The Animation area was renamed Execution; keep old deep links working. */}
                  <Route path="animation/*" element={<AnimationToExecutionRedirect />} />
                  <Route path="lessons" element={errorWrapper(Lessons)()} />
                  <Route path="findings" element={errorWrapper(SimulationFindings)()} />
                  {/* An autonomous run's attack path renders as an action timeline instead of the
                    finding-centric manual-BAS view. That switch is derived inside SimulationAttackPath
                    from the selected simulation's durable exercise_autonomous marker, so a finished
                    autonomous run keeps action-centric rendering even after its live run row is gone. */}
                  {hasWorkflow && <Route path="attack-path" element={errorWrapper(SimulationAttackPath)()} />}
                  {/* Simulation-scoped custom dashboard, surfaced as the Statistics tab. */}
                  <Route path="statistics" element={errorWrapper(SimulationStatistics)()} />
                  {/* The simulation's graph: its injects, their targets and the run's results. */}
                  {canAccessAssets && <Route path="graph" element={<EntityGraph type="SIMULATION" entityId={exercise.exercise_id} variant="embedded" />} />}
                  {/* Statistics replaced the hero dashboard quick action and the old
                    Analysis tab; keep redirects for old links. */}
                  <Route path="dashboard" element={<Navigate to={`/admin/simulations/${exercise.exercise_id}/statistics`} replace />} />
                  <Route path="analysis" element={<Navigate to={`/admin/simulations/${exercise.exercise_id}/statistics`} replace />} />
                  {/* On an autonomous run the AI provisions and drives the attack path, so scope / logic
                    are exposed read-only for inspection instead of the manual editors. */}
                  <Route
                    path="scope"
                    element={isAutonomous ? errorWrapper(SimulationScope)({
                      readOnly: true,
                      autonomousTimeoutSeconds: autonomousRun?.autonomous_run_timeout_seconds,
                    }) : errorWrapper(SimulationScope)()}
                  />
                  <Route path="logic" element={isAutonomous ? errorWrapper(SimulationLogic)({ isAutonomous: true }) : errorWrapper(SimulationLogic)()} />
                  {/* Not found */}
                  <Route path="*" element={<NotFound />} />
                </Routes>
              </Suspense>
            </SimulationShell>
          </div>
          {isAutonomous && (
            <AutonomousReasoningPanel
              run={autonomousRun}
              onRunUpdate={onAutonomousRunUpdate}
              onTimelineEvents={setCockpitTimeline}
              width={panelWidth}
              onWidthChange={setPanelWidth}
              readOnly
            />
          )}
        </DocumentContext.Provider>
      </PermissionsContext.Provider>
    </AutonomousContext.Provider>
  );
};

const Index = () => {
  // Standard hooks
  const [pristine, setPristine] = useState(true);
  const [loading, setLoading] = useState(true);
  const { t } = useFormatter();
  const dispatch = useAppDispatch();
  // Fetching data
  const { exerciseId } = useParams() as { exerciseId: ExerciseType['exercise_id'] };
  const { exercise } = useHelper((helper: ExercisesHelper) => ({ exercise: helper.getExercise(exerciseId) }));
  // Detect whether this simulation is an autonomous (AI-driven) run, so we can render the AI
  // cockpit (reasoning panel + gated tabs) instead of the manual chaining editor. Forward the
  // durable exercise_autonomous marker as a POSITIVE hint only: a marked simulation keeps the
  // Loader up across a transient post-reload 404 (no manual-editor flash) and re-probes fast,
  // while an unmarked one probes as before - `false` is deliberately NOT forwarded, because
  // simulations provisioned before the marker existed carry false while still being autonomous.
  const { run: autonomousRun, resolved: autonomousResolved, setRun: setAutonomousRun } = useAutonomousRunForSimulation(
    exerciseId,
    exercise?.exercise_autonomous === true ? true : undefined,
  );
  useDataLoader(() => {
    setLoading(true);
    dispatch(fetchExercise(exerciseId)).finally(() => {
      setLoading(false);
    });
  }, [exerciseId]);

  // Fetch the scenario only once per simulation id: the exercise object gets a
  // new identity on every Redux update (e.g. SSE), which used to re-trigger
  // this effect and re-fetch the scenario redundantly.
  const scenarioRequestedForRef = useRef<ExerciseType['exercise_id'] | undefined>(undefined);
  useEffect(() => {
    if (!exercise) return;
    if (scenarioRequestedForRef.current === exercise.exercise_id) return;
    scenarioRequestedForRef.current = exercise.exercise_id;
    setLoading(true);
    if (!exercise.exercise_scenario) {
      setPristine(false);
      setLoading(false);
    } else {
      dispatch(fetchScenarioFromSimulation(exercise.exercise_id))
        .finally(() => {
          setPristine(false);
          setLoading(false);
        });
    }
  }, [exercise, dispatch]);

  const exerciseInjectContext = useInjectContextForExercise(exercise);

  // avoid to show loader if something trigger useDataLoader
  if ((pristine && loading) || !autonomousResolved) {
    return <Loader />;
  }
  if (!loading && !exercise) {
    return (
      <Alert severity="warning">
        <AlertTitle>{t('Warning')}</AlertTitle>
        {t('Simulation is currently unavailable or you do not have sufficient permissions to access it.')}
      </Alert>
    );
  }
  return (
    <InjectContext.Provider value={exerciseInjectContext}>
      <IndexComponent
        exercise={exercise}
        autonomousRun={autonomousRun}
        onAutonomousRunUpdate={setAutonomousRun}
      />
    </InjectContext.Provider>
  );
};

export default Index;
