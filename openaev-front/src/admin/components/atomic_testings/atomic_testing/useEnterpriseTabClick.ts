import { type SyntheticEvent } from 'react';
import { useNavigate } from 'react-router';

import useEnterpriseEdition from '../../../../utils/hooks/useEnterpriseEdition';

/**
 * Click handler of an Enterprise Edition tab of an inject result: without a validated license it opens the
 * Enterprise Edition dialog instead of the tab.
 */
const useEnterpriseTabClick = () => {
  const navigate = useNavigate();
  const { isValidated, openDialog, setEEFeatureDetectedInfo } = useEnterpriseEdition();

  return (feature: string, path: string) => (event: SyntheticEvent) => {
    event.preventDefault();
    if (isValidated) {
      navigate(path);
    } else {
      setEEFeatureDetectedInfo(feature);
      openDialog();
    }
  };
};

export default useEnterpriseTabClick;
