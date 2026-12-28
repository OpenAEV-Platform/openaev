import { lazy } from 'react';
import { Route, Routes } from 'react-router';

import { errorWrapper } from '../../../../components/Error';
import NotFound from '../../../../components/NotFound';
import type { InjectResultOverviewOutput } from '../../../../utils/api-types';
import { useIsFeatureEnabled } from '../../../../utils/utils';
import SnapshotRemediationProvider from '../../threat_arsenal/utils/SnapshotRemediationProvider';
import { hasMitigationTab, hasTechnicalAction } from './atomicTestingTabUtils';

interface Props { injectResultOverview: InjectResultOverviewOutput }

const AtomicTesting = lazy(() => import('./AtomicTesting'));
const AtomicTestingExecutionDetails = lazy(() => import('./AtomicTestingExecutionDetails'));
const AtomicTestingFindings = lazy(() => import('./AtomicTestingFindings'));
const AtomicTestingPayloadInfo = lazy(() => import('./payload_info/AtomicTestingPayloadInfo'));
const AtomicTestingRemediations = lazy(() => import('./AtomicTestingRemediations'));
const AtomicTestingRemediation = lazy(() => import('./AtomicTestingRemediation'));
const AtomicTestingMitigation = lazy(() => import('./AtomicTestingMitigation'));

const AtomicTestingRoutes = ({ injectResultOverview }: Props) => {
  const isRemediationEnabled = useIsFeatureEnabled('MITIGATION_REMEDIATION');
  return (
    <SnapshotRemediationProvider>
      <Routes>
        <Route path="" element={errorWrapper(AtomicTesting)()} />
        <Route path="execution_details" element={errorWrapper(AtomicTestingExecutionDetails)()} />
        {hasTechnicalAction(injectResultOverview) && (
          <Route path="findings" element={errorWrapper(AtomicTestingFindings)()} />
        )}
        {isRemediationEnabled && (
          <Route path="remediation" element={errorWrapper(AtomicTestingRemediation)()} />
        )}
        {injectResultOverview.inject_injector_contract?.injector_contract_payload && (
          <>
            <Route path="payload_info" element={errorWrapper(AtomicTestingPayloadInfo)()} />
            {!isRemediationEnabled && <Route path="remediations" element={errorWrapper(AtomicTestingRemediations)()} />}
          </>
        )}
        {isRemediationEnabled && hasMitigationTab(injectResultOverview) && (
          <Route path="remediations" element={errorWrapper(AtomicTestingMitigation)()} />
        )}
        <Route path="*" element={<NotFound />} />
      </Routes>
    </SnapshotRemediationProvider>
  );
};
export default AtomicTestingRoutes;
