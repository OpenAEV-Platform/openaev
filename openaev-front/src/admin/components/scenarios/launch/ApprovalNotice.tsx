import { Alert } from '@filigran/design-system';
import { type FunctionComponent } from 'react';

import { useFormatter } from '../../../../components/i18n';
import { type LaunchTarget } from './launchTarget';
import recurrenceSentence from './recurrenceSentence';

// Says, beside the final Launch action, that launching a waiting scenario also approves it.
const ApprovalNotice: FunctionComponent<{ scenario: LaunchTarget }> = ({ scenario }) => {
  const { t, locale, fld } = useFormatter();

  if (!scenario.isAwaitingApproval) {
    return null;
  }

  const description = () => {
    if (!scenario.recurrence) {
      return t('By launching, you approve this scenario. The simulation starts now.');
    }
    const recurrence = recurrenceSentence(scenario, {
      t,
      locale,
      fld,
    });
    return recurrence
      ? t('By launching, you approve this scenario. The first simulation starts now, then the scenario runs on this schedule: {recurrence}.', { recurrence })
      : t('By launching, you approve this scenario. The first simulation starts now, then the scenario runs on its schedule.');
  };

  return (
    <Alert
      elevation={1}
      severity="warning"
      title={t('Awaiting approval')}
      description={description()}
    />
  );
};

export default ApprovalNotice;
