import { useCallback, useEffect, useRef, useState } from 'react';
import { interval } from 'rxjs';

import { fetchInjectResultOverviewOutput } from '../../../../actions/atomic_testings/atomic-testing-actions';
import { type ExpectationResultsByType, type InjectResultOverviewOutput } from '../../../../utils/api-types';
import { FIVE_SECONDS } from '../../../../utils/Time';

export type ExpectationOutcome = 'success' | 'failure';

const RESOLVED_RESULTS: ExpectationResultsByType['avgResult'][] = ['SUCCESS', 'FAILED', 'PARTIAL'];

/**
 * Outcome of the expectation types that left PENDING between two results. When several did, the
 * prevention decides: it says whether the attack went through.
 */
const toResolvedOutcome = (
  previous: ExpectationResultsByType[],
  next: ExpectationResultsByType[],
): ExpectationOutcome | undefined => {
  const previousResults = new Map(previous.map(result => [result.type, result.avgResult]));
  const resolved = next.filter(result => previousResults.get(result.type) === 'PENDING' && RESOLVED_RESULTS.includes(result.avgResult));
  if (resolved.length === 0) {
    return undefined;
  }
  const decisive = resolved.find(result => result.type === 'PREVENTION') ?? resolved[0];
  return decisive.avgResult === 'SUCCESS' ? 'success' : 'failure';
};

// A collector verdict only changes the expectations, not the inject's update date
const hasChanged = (current: InjectResultOverviewOutput, next: InjectResultOverviewOutput) => current.inject_updated_at !== next.inject_updated_at
  || JSON.stringify(current.inject_expectation_results) !== JSON.stringify(next.inject_expectation_results);

/**
 * Re-fetches the inject result every five seconds and replaces it when the inject or its expectation
 * results changed. Returns the outcome of the expectations that just left PENDING, until cleared.
 */
const useInjectResultPolling = (
  injectId: string,
  current: InjectResultOverviewOutput | undefined,
  setCurrent: (result: InjectResultOverviewOutput) => void,
) => {
  // ?celebrate=success or ?celebrate=failure on the page plays the animation on load, for demos
  const [outcome, setOutcome] = useState<ExpectationOutcome | undefined>(() => {
    const preview = new URLSearchParams(window.location.search).get('celebrate');
    return preview === 'success' || preview === 'failure' ? preview : undefined;
  });
  const currentRef = useRef(current);
  useEffect(() => {
    currentRef.current = current;
  }, [current]);

  useEffect(() => {
    const subscription = interval(FIVE_SECONDS).subscribe(() => {
      fetchInjectResultOverviewOutput(injectId).then((result: { data: InjectResultOverviewOutput }) => {
        const previous = currentRef.current;
        if (!previous || !hasChanged(previous, result.data)) {
          return;
        }
        const resolvedOutcome = toResolvedOutcome(previous.inject_expectation_results ?? [], result.data.inject_expectation_results ?? []);
        if (resolvedOutcome) {
          setOutcome(resolvedOutcome);
        }
        setCurrent(result.data);
      }).catch(() => {
        subscription.unsubscribe();
      });
    });
    return () => {
      subscription.unsubscribe();
    };
  }, [injectId, setCurrent]);

  const clearOutcome = useCallback(() => setOutcome(undefined), []);
  const celebrate = useCallback((replayed: ExpectationOutcome) => setOutcome(replayed), []);

  return {
    outcome,
    clearOutcome,
    celebrate,
  };
};

export default useInjectResultPolling;
