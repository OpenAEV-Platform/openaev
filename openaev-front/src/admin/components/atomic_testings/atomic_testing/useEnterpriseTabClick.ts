import { type SyntheticEvent } from 'react';

import useEnterpriseEdition from '../../../../utils/hooks/useEnterpriseEdition';

/**
 * Click handler of an Enterprise Edition tab of an inject result: without a validated license it opens the
 * Enterprise Edition dialog instead of the tab.
 */
const useEnterpriseTabClick = () => {
  const { isValidated, openDialog, setEEFeatureDetectedInfo } = useEnterpriseEdition();

  return (feature: string) => (event: SyntheticEvent) => {
    // With a license the link opens the tab itself, so ⌘-click still opens it in a new tab.
    if (isValidated) {
      return;
    }
    event.preventDefault();
    setEEFeatureDetectedInfo(feature);
    openDialog();
  };
};

export default useEnterpriseTabClick;
