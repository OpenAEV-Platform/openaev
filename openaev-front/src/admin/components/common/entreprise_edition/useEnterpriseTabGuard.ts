import { useEffect } from 'react';

import useEnterpriseEdition from '../../../../utils/hooks/useEnterpriseEdition';

/** Without a license, opening a tab of Enterprise Edition leaves it and opens the Enterprise Edition dialog. */
const useEnterpriseTabGuard = (currentTab: string, enterpriseTabs: Record<string, string>, onDenied: () => void) => {
  const {
    isValidated,
    openDialog,
    setEEFeatureDetectedInfo,
  } = useEnterpriseEdition();
  useEffect(() => {
    if (enterpriseTabs[currentTab] && !isValidated) {
      onDenied();
      setEEFeatureDetectedInfo(enterpriseTabs[currentTab]);
      openDialog();
    }
  }, [currentTab, isValidated]);
};

export default useEnterpriseTabGuard;
