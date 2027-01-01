import { Tabs, TabsList, TabsTrigger } from '@filigran/design-system';
import { Link, useLocation } from 'react-router';

import { BACK_LABEL, BACK_URI } from '../../../../../components/Breadcrumbs';
import { useFormatter } from '../../../../../components/i18n';
import type { Exercise as ExerciseType, InjectResultOverviewOutput } from '../../../../../utils/api-types';
import useEnterpriseEdition from '../../../../../utils/hooks/useEnterpriseEdition';
import { useIsFeatureEnabled } from '../../../../../utils/utils';
import { hasMitigationTab, hasTechnicalAction } from '../../../atomic_testings/atomic_testing/atomicTestingTabUtils';
import useEnterpriseTabClick from '../../../atomic_testings/atomic_testing/useEnterpriseTabClick';
import EEChip from '../../../common/entreprise_edition/EEChip';

interface Props {
  injectResultOverview: InjectResultOverviewOutput;
  exercise: ExerciseType;
  backlabel?: string | null;
  backuri?: string | null;
}

const InjectIndexTabs = ({ injectResultOverview, exercise, backlabel, backuri }: Props) => {
  const { t } = useFormatter();
  const location = useLocation();
  const base = `/admin/simulations/${exercise.exercise_id}/injects/${injectResultOverview.inject_id}`;
  const tabValue = location.pathname;
  const current = (path: string) => (tabValue === path ? 'page' : undefined);
  const hasPayload = !!injectResultOverview.inject_injector_contract?.injector_contract_payload;
  const isRemediationEnabled = useIsFeatureEnabled('MITIGATION_REMEDIATION');
  // The detection rules are mitigations: with the remediation in its own tab, their tab is the Mitigation one.
  const detectionRulesLabel = isRemediationEnabled ? t('Mitigation') : t('Remediations');
  // Mitigations are for what got through; their generic part works without a license, so the tab is not locked.
  const showsDetectionRules = isRemediationEnabled ? hasMitigationTab(injectResultOverview) : hasPayload;

  const computePath = (path: string) => {
    if (backlabel && backuri) {
      return path + `?${BACK_LABEL}=${backlabel}&${BACK_URI}=${backuri}`;
    }
    return path;
  };

  const { isValidated: isValidatedEnterpriseEdition } = useEnterpriseEdition();
  const onEnterpriseTabClick = useEnterpriseTabClick();

  // Route-based tabs: the panels are the routed pages, so every tab is a real link.
  return (
    <Tabs value={tabValue} panels="external">
      <TabsList>
        <TabsTrigger value={base} asChild>
          <Link to={computePath(base)} aria-current={current(base)}>{t('Overview')}</Link>
        </TabsTrigger>
        <TabsTrigger value={`${base}/execution_details`} asChild>
          <Link to={computePath(`${base}/execution_details`)} aria-current={current(`${base}/execution_details`)}>{t('Execution details')}</Link>
        </TabsTrigger>
        {hasPayload && (
          <TabsTrigger value={`${base}/payload_info`} asChild>
            <Link to={computePath(`${base}/payload_info`)} aria-current={current(`${base}/payload_info`)}>{t('Action details')}</Link>
          </TabsTrigger>
        )}
        {hasTechnicalAction(injectResultOverview) && (
          <TabsTrigger value={`${base}/findings`} asChild>
            <Link to={computePath(`${base}/findings`)} aria-current={current(`${base}/findings`)}>{t('Findings')}</Link>
          </TabsTrigger>
        )}
        {isRemediationEnabled && (
          <TabsTrigger value={`${base}/remediation`} asChild>
            <Link
              to={computePath(`${base}/remediation`)}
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
              to={computePath(`${base}/remediations`)}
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
export default InjectIndexTabs;
