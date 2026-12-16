import { Link as FdsLink, Paper, Text } from '@filigran/design-system';
import { useContext } from 'react';
import { Link } from 'react-router';

import { useFormatter } from '../../../../components/i18n';
import { THREAT_ARSENAL_BASE_URL } from '../../../../constants/BaseUrls';
import RemediationView from '../../remediations/RemediationView';
import { InjectResultOverviewOutputContext } from '../InjectResultOverviewOutputContext';

// The remediation belongs to the action, so it is read here and written in the Threat Arsenal.
const AtomicTestingRemediation = () => {
  const { t } = useFormatter();
  const { injectResultOverviewOutput } = useContext(InjectResultOverviewOutputContext);
  const remediation = injectResultOverviewOutput?.inject_remediation;
  const actionId = injectResultOverviewOutput?.inject_injector_contract?.injector_contract_id;

  return (
    <Paper
      padding={24}
      title={t('Remediation')}
      action={actionId ? (
        <FdsLink asChild>
          <Link to={`${THREAT_ARSENAL_BASE_URL}?action=${encodeURIComponent(actionId)}`}>{t('Open in Threat Arsenal')}</Link>
        </FdsLink>
      ) : undefined}
    >
      {remediation
        ? <RemediationView remediation={remediation} />
        : <Text variant="content-base" className="text-default-secondary">{t('No remediation was written for this action yet.')}</Text>}
    </Paper>
  );
};

export default AtomicTestingRemediation;
