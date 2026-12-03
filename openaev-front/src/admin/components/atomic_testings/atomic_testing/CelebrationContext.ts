import { createContext } from 'react';

import { type ExpectationOutcome } from './useInjectResultPolling';

interface CelebrationContextType {
  // Plays the full screen animation again; absent outside the inject result pages
  celebrate?: (outcome: ExpectationOutcome) => void;
}

const CelebrationContext = createContext<CelebrationContextType>({});

export default CelebrationContext;
