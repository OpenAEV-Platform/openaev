import { useEffect, useState } from 'react';

import { type ThreatArsenalRemediationInput, type ThreatArsenalRemediationOutput } from '../../../../utils/api-types';
import useEnterpriseEdition from '../../../../utils/hooks/useEnterpriseEdition';
import { isRemediationReviewed, withRemediationIf } from '../utils/actionFormValues';

export const REMEDIATION_TAB = 'Remediation';

interface Props {
  enabled: boolean;
  currentTab: string;
  // The user changed the remediation fields.
  dirty: boolean;
  // The remediation as the backend holds it.
  initialSaved?: ThreatArsenalRemediationOutput;
}

/** What a form with a Remediation tab needs to send it: opening an outdated one counts as a review. */
const useRemediationTab = ({ enabled, currentTab, dirty, initialSaved }: Props) => {
  const { isValidated } = useEnterpriseEdition();
  const [saved, setSaved] = useState(initialSaved);
  const [opened, setOpened] = useState(false);
  useEffect(() => {
    if (currentTab === REMEDIATION_TAB && isValidated) {
      setOpened(true);
    }
  }, [currentTab, isValidated]);
  const reviews = isRemediationReviewed({
    enabled,
    outdated: !!saved?.threat_arsenal_remediation_outdated,
    opened,
  });
  const toInput = <T extends { action_remediation?: ThreatArsenalRemediationInput }>(data: T): T => withRemediationIf(data, {
    changed: enabled && dirty,
    reviewed: reviews,
    saved,
  });
  return {
    saved,
    setSaved,
    reviews,
    toInput,
  };
};

export default useRemediationTab;
