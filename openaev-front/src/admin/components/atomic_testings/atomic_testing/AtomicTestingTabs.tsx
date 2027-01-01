import { Tabs, TabsList, TabsTrigger } from '@filigran/design-system';
import { Link, useLocation } from 'react-router';

import { useFormatter } from '../../../../components/i18n';
import type { InjectResultOverviewOutput } from '../../../../utils/api-types';
import useEnterpriseEdition from '../../../../utils/hooks/useEnterpriseEdition';
import { useIsFeatureEnabled } from '../../../../utils/utils';
import EEChip from '../../common/entreprise_edition/EEChip';
import { hasMitigationTab, hasTechnicalAction } from './atomicTestingTabUtils';
import useEnterpriseTabClick from './useEnterpriseTabClick';

interface Props { injectResultOverview: InjectResultOverviewOutput }

const AtomicTestingTabs = ({ injectResultOverview }: Props) => {
  const { t } = useFormatter();
  const location = useLocation();
  const { isValidated: isValidatedEnterpriseEdition } = useEnterpriseEdition();
  const onEnterpriseTabClick = useEnterpriseTabClick();
  const isRemediationEnabled = useIsFeatureEnabled('MITIGATION_REMEDIATION');

  const base = `/admin/atomic_testings/${injectResultOverview.inject_id}`;
  const tabValue = location.pathname;
  const current = (path: string) => (tabValue === path ? 'page' : undefined);
  const hasPayload = !!injectResultOverview.inject_injector_contract?.injector_contract_payload;
  // The detection rules are mitigations: with the remediation in its own tab, their tab is the Mitigation one.
  const detectionRulesLabel = isRemediationEnabled ? t('Mitigation') : t('Remediations');
  // Mitigations are for what got through; their generic part works without a license, so the tab is not locked.
  const showsDetectionRules = isRemediationEnabled ? hasMitigationTab(injectResultOverview) : hasPayload;

  // Route-based tabs: the panels are the routed pages, so every tab is a real link.
  return (
    <Tabs value={tabValue} panels="external">
      <TabsList>
        <TabsTrigger value={base} asChild>
          <Link to={base} aria-current={current(base)}>{t('Overview')}</Link>
        </TabsTrigger>
        <TabsTrigger value={`${base}/execution_details`} asChild>
          <Link to={`${base}/execution_details`} aria-current={current(`${base}/execution_details`)}>{t('Execution details')}</Link>
        </TabsTrigger>
        {hasPayload && (
          <TabsTrigger value={`${base}/payload_info`} asChild>
            <Link to={`${base}/payload_info`} aria-current={current(`${base}/payload_info`)}>{t('Action details')}</Link>
          </TabsTrigger>
        )}
        {hasTechnicalAction(injectResultOverview) && (
          <TabsTrigger value={`${base}/findings`} asChild>
            <Link to={`${base}/findings`} aria-current={current(`${base}/findings`)}>{t('Findings')}</Link>
          </TabsTrigger>
        )}
        {isRemediationEnabled && (
          <TabsTrigger value={`${base}/remediation`} asChild>
            <Link
              to={`${base}/remediation`}
              onClick={onEnterpriseTabClick(t('Remediation'))}
              aria-current={current(`${base}/remediation`)}
            >
              {t('Remediation')}
              {!isValidatedEnterpriseEdition && <EEChip />}
            </Link>
          </TabsTrigger>
        )}
        {showsDetectionRules && (
          <TabsTrigger value={`${base}/remediations`} asChild>
            <Link
              to={`${base}/remediations`}
              onClick={isRemediationEnabled ? undefined : onEnterpriseTabClick(t('Remediation'))}
              aria-current={current(`${base}/remediations`)}
            >
              {detectionRulesLabel}
              {!isRemediationEnabled && !isValidatedEnterpriseEdition && <EEChip />}
            </Link>
          </TabsTrigger>
        )}
      </TabsList>
    </Tabs>
  );
};
export default AtomicTestingTabs;
