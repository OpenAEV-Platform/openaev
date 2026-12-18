import { Spinner, Tabs, TabsContent, TabsList, TabsTrigger } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent, type ReactNode, useState } from 'react';

import { fetchAttackPatterns } from '../../../../../actions/AttackPattern';
import { fetchWorkflowActionDetails, fetchWorkflowActionPayloadDocuments } from '../../../../../actions/chaining/workflow-actions';
import { fetchDomains } from '../../../../../actions/domains/domain-actions';
import { useFormatter } from '../../../../../components/i18n';
import type { Document, WorkflowActionDetailsOutput } from '../../../../../utils/api-types';
import { useAppDispatch } from '../../../../../utils/hooks';
import { arrayToRecord } from '../../../../../utils/utils';
import ThreatArsenalActionOverview from '../../../threat_arsenal/ThreatArsenalActionOverview';
import { toPayload } from '../../../threat_arsenal/utils/actionPayload';

const CONFIGURATION_TAB = 'Action configuration';
const DETAILS_TAB = 'Action details';

interface Props {
  workflowId: string;
  injectorContractId: string;
  configuration: ReactNode;
}

/**
 * Tabs of an existing step's action: its configuration, and what its payload runs as the threat
 * arsenal shows it. The details load the first time their tab opens.
 */
const ActionTabs: FunctionComponent<Props> = ({ workflowId, injectorContractId, configuration }) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const dispatch = useAppDispatch();
  const [activeTab, setActiveTab] = useState(CONFIGURATION_TAB);
  const [details, setDetails] = useState<WorkflowActionDetailsOutput | null>(null);
  const [documentsMap, setDocumentsMap] = useState<Record<string, Document> | null>(null);
  const [loading, setLoading] = useState(false);

  const loadDetails = () => {
    setLoading(true);
    // Attack pattern and domain chips resolve through the Redux maps.
    dispatch(fetchAttackPatterns());
    dispatch(fetchDomains());
    Promise.all([
      fetchWorkflowActionDetails(workflowId, injectorContractId),
      fetchWorkflowActionPayloadDocuments(workflowId, injectorContractId),
    ])
      .then(([loadedDetails, documents]) => {
        setDocumentsMap(arrayToRecord<Document, 'document_id'>(documents, 'document_id'));
        setDetails(loadedDetails);
      })
      .catch(() => setDetails(null))
      .finally(() => setLoading(false));
  };

  const handleTabChange = (tab: string) => {
    setActiveTab(tab);
    if (tab === DETAILS_TAB && !details && !loading) {
      loadDetails();
    }
  };

  return (
    <Tabs
      value={activeTab}
      onValueChange={handleTabChange}
      style={{
        display: 'flex',
        flexDirection: 'column',
        gap: theme.spacing(2),
      }}
    >
      <TabsList>
        <TabsTrigger value={CONFIGURATION_TAB}>{t(CONFIGURATION_TAB)}</TabsTrigger>
        <TabsTrigger value={DETAILS_TAB}>{t(DETAILS_TAB)}</TabsTrigger>
      </TabsList>
      {/* Both panels stay mounted so the configuration keeps what was typed; the library leaves a
          force-mounted panel visible, so the inactive one is hidden here. */}
      <TabsContent value={CONFIGURATION_TAB} forceMount hidden={activeTab !== CONFIGURATION_TAB}>
        {configuration}
      </TabsContent>
      <TabsContent value={DETAILS_TAB} forceMount hidden={activeTab !== DETAILS_TAB}>
        {loading && <Spinner />}
        {details && (
          <ThreatArsenalActionOverview
            action={details.action}
            payload={toPayload(details.action_details)}
            // Expectations are already editable in the configuration tab.
            expectations={[]}
            providing={details.action_details.action_providing}
            documentsMap={documentsMap ?? undefined}
            loading={false}
          />
        )}
      </TabsContent>
    </Tabs>
  );
};

export default ActionTabs;
