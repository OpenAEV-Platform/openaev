import { type FunctionComponent, Suspense, useEffect, useState } from 'react';
import { useParams } from 'react-router';

import { fetchInjectResultOverviewOutput } from '../../../../../actions/atomic_testings/atomic-testing-actions';
import { fetchExercise } from '../../../../../actions/Exercise';
import { type ExercisesHelper } from '../../../../../actions/exercises/exercise-helper';
import Loader from '../../../../../components/Loader';
import NotFound from '../../../../../components/NotFound';
import { useHelper } from '../../../../../store';
import { type Exercise as ExerciseType, type InjectResultOverviewOutput } from '../../../../../utils/api-types';
import { useAppDispatch } from '../../../../../utils/hooks';
import useDataLoader from '../../../../../utils/hooks/useDataLoader';
import { INHERITED_CONTEXT } from '../../../../../utils/permissions/types';
import useSimulationPermissions from '../../../../../utils/permissions/useSimulationPermissions';
import AtomicTestingRoutes from '../../../atomic_testings/atomic_testing/AtomicTestingRoutes';
import CelebrationContext from '../../../atomic_testings/atomic_testing/CelebrationContext';
import ExpectationOutcomeCelebration from '../../../atomic_testings/atomic_testing/ExpectationOutcomeCelebration';
import useInjectResultPolling from '../../../atomic_testings/atomic_testing/useInjectResultPolling';
import { InjectResultOverviewOutputContext } from '../../../atomic_testings/InjectResultOverviewOutputContext';
import { PermissionsContext, type PermissionsContextType } from '../../../common/Context';
import InjectIndexHeader from './InjectIndexHeader';

const InjectIndexComponent: FunctionComponent<{
  exercise: ExerciseType;
  injectResult: InjectResultOverviewOutput;
}> = ({
  exercise,
  injectResult,
}) => {
  const permissionsContext: PermissionsContextType = {
    permissions: useSimulationPermissions(exercise.exercise_id, exercise),
    inherited_context: INHERITED_CONTEXT.SIMULATION,
  };

  const [injectResultOverviewOutput, setInjectResultOverviewOutput] = useState<InjectResultOverviewOutput>(injectResult);

  const updateInjectResultOverviewOutput = (newData: InjectResultOverviewOutput) => {
    setInjectResultOverviewOutput(newData);
  };

  const { outcome, clearOutcome, celebrate } = useInjectResultPolling(injectResult.inject_id, injectResultOverviewOutput, setInjectResultOverviewOutput);

  return (
    <InjectResultOverviewOutputContext.Provider value={{
      injectResultOverviewOutput,
      updateInjectResultOverviewOutput,
    }}
    >
      <PermissionsContext.Provider value={permissionsContext}>
        <CelebrationContext.Provider value={{ celebrate }}>
          <InjectIndexHeader injectResultOverview={injectResultOverviewOutput} exercise={exercise} />
          <Suspense fallback={<Loader />}>
            <AtomicTestingRoutes injectResultOverview={injectResultOverviewOutput} />
          </Suspense>
        </CelebrationContext.Provider>
        {outcome && <ExpectationOutcomeCelebration outcome={outcome} onClose={clearOutcome} />}
      </PermissionsContext.Provider>
    </InjectResultOverviewOutputContext.Provider>
  );
};

const InjectIndex = () => {
  // Standard hooks
  const dispatch = useAppDispatch();
  // Fetching data
  const { exerciseId } = useParams() as { exerciseId: ExerciseType['exercise_id'] };
  const { injectId } = useParams() as { injectId: InjectResultOverviewOutput['inject_id'] };
  const exercise = useHelper((helper: ExercisesHelper) => helper.getExercise(exerciseId));
  useDataLoader(() => {
    dispatch(fetchExercise(exerciseId));
  });
  const [injectResultOutput, setInjectResultOverviewOutput] = useState<InjectResultOverviewOutput>();
  const [loadingInject, setLoadingInject] = useState(true);

  useEffect(() => {
    setLoadingInject(true);
    fetchInjectResultOverviewOutput(injectId)
      .then((result: { data: InjectResultOverviewOutput }) => {
        setInjectResultOverviewOutput(result.data);
      })
      // 404 (deleted inject - e.g. its injector contract or phishing landing page was removed)
      // or 403 masked as 404: swallow the rejection, the render below decides what to show.
      .catch(() => setInjectResultOverviewOutput(undefined))
      .finally(() => setLoadingInject(false));
  }, [injectId]);

  if (loadingInject) {
    return <Loader />;
  }

  // The fetch completed without a result: the inject does not exist (anymore) or is not
  // accessible. Render a proper not-found instead of the previous infinite loader (#4844).
  if (!injectResultOutput) {
    return <NotFound />;
  }

  if (exercise) {
    return <InjectIndexComponent exercise={exercise} injectResult={injectResultOutput} />;
  }
  return <Loader />;
};

export default InjectIndex;
