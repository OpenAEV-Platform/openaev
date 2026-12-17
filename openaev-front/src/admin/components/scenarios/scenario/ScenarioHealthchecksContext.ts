import { createContext, useContext } from 'react';

import { type HealthCheck } from '../../../../utils/api-types';

const ScenarioHealthchecksContext = createContext<HealthCheck[]>([]);

// The healthchecks of the scenario, loaded once by ScenarioHealthchecks for the whole page.
export const useScenarioHealthchecks = () => useContext(ScenarioHealthchecksContext);

export default ScenarioHealthchecksContext;
