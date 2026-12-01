import { useEffect, useState } from 'react';

import { type HealthCheck, type Inject } from '../../../../utils/api-types';
import { MESSAGING$ } from '../../../../utils/Environment';

const NO_HEALTHCHECKS: HealthCheck[] = [];

// The date of the last change of any of the injects, empty when there is none.
export const latestInjectUpdate = (injects: Inject[]) => injects.reduce(
  (latest, inject) => (inject.inject_updated_at > latest ? inject.inject_updated_at : latest),
  '',
);

// The healthchecks of a scenario or a simulation. They are loaded again when a value of `refreshOn`
// changes, when the Logic tab signals a step change, and when the page is shown again: a payload
// revoked or lifted elsewhere changes none of the values the page holds.
const useHealthchecks = (
  id: string,
  search: (id: string) => Promise<{ data: HealthCheck[] }>,
  refreshOn: unknown[],
) => {
  const [loaded, setLoaded] = useState<{
    id: string;
    healthchecks: HealthCheck[];
  }>({
    id,
    healthchecks: NO_HEALTHCHECKS,
  });
  // The store hands out new objects on unrelated updates: compare the values, not the references.
  const refreshKey = JSON.stringify(refreshOn);

  useEffect(() => {
    let stale = false;
    const refresh = () => {
      search(id).then((result) => {
        if (!stale) setLoaded({
          id,
          healthchecks: result.data,
        });
      });
    };
    const onVisibilityChange = () => {
      if (document.visibilityState === 'visible') refresh();
    };
    refresh();
    const subscription = MESSAGING$.refreshHealthchecks.subscribe(refresh);
    document.addEventListener('visibilitychange', onVisibilityChange);
    return () => {
      stale = true;
      subscription.unsubscribe();
      document.removeEventListener('visibilitychange', onVisibilityChange);
    };
  }, [id, search, refreshKey]);

  // The checks of the previous scenario or simulation are not shown while the new ones load.
  return loaded.id === id ? loaded.healthchecks : NO_HEALTHCHECKS;
};

export default useHealthchecks;
