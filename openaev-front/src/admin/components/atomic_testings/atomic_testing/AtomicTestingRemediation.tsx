import { Link as FdsLink, Paper, Text } from '@filigran/design-system';
import { useContext } from 'react';
import { Link } from 'react-router';

import { useFormatter } from '../../../../components/i18n';
import useEnterpriseEdition from '../../../../utils/hooks/useEnterpriseEdition';
import NoEnterpriseEdition from '../../../../utils/permissions/NoEnterpriseEdition';
import RemediationView from '../../remediations/RemediationView';
import { remediationTabLink } from '../../threat_arsenal/hook/useOpenedAction';
import { InjectResultOverviewOutputContext } from '../InjectResultOverviewOutputContext';

// The remediation belongs to the action, so it is read here and written in the Threat Arsenal.
const AtomicTestingRemediation = () => {
  const { t } = useFormatter();
  const { isValidated } = useEnterpriseEdition();
  const { injectResultOverviewOutput } = useContext(InjectResultOverviewOutputContext);
  const remediation = injectResultOverviewOutput?.inject_remediation;
  const actionId = injectResultOverviewOutput?.inject_injector_contract?.injector_contract_id;

  return (
    <Paper
      padding={24}
      title={t('Remediation')}
      action={actionId && isValidated ? (
        <FdsLink asChild>
          <Link to={remediationTabLink(actionId)}>{t('Open in Threat Arsenal')}</Link>
        </FdsLink>
      ) : undefined}
    >
      {/* Without a license the backend hides the remediation: an empty page would say there is none. */}
      {!isValidated && <NoEnterpriseEdition />}
      {isValidated && (remediation
        ? <RemediationView remediation={remediation} />
        : <Text variant="content-base" className="text-default-secondary">{t('No remediation was written for this action yet.')}</Text>)}
    </Paper>
  );
};

export default AtomicTestingRemediation;
