import { Alert, Button, Tabs, TabsList, TabsTrigger } from '@filigran/design-system';
import { PlayArrowOutlined } from '@mui/icons-material';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent, type ReactNode } from 'react';

import Drawer from '../../../components/common/Drawer';
import { useFormatter } from '../../../components/i18n';
import { type Payload, type ThreatArsenalAction } from '../../../utils/api-types';
import { useAbility } from '../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../utils/permissions/types';
import CatalogPayloadVersionPreview from './catalog/CatalogPayloadVersionPreview';
import PayloadHistoryTab from './history/PayloadHistoryTab';
import useActionDrawer from './hook/useActionDrawer';
import { type OpenedTab } from './hook/useOpenedAction';
import PayloadRevocationBanner from './revocation/PayloadRevocationBanner';
import ThreatArsenalActionOverview from './ThreatArsenalActionOverview';
import { toPayload } from './utils/actionPayload';
import { isShownRevoked } from './utils/threatArsenalStatusUtils';
import PayloadVersionSelect from './versions/PayloadVersionSelect';
import PayloadVersionsTab from './versions/PayloadVersionsTab';

interface Props {
  open: boolean;
  onClose: () => void;
  threatArsenalAction: ThreatArsenalAction | null;
  initialTab?: OpenedTab;
  onRunTest?: (action: ThreatArsenalAction) => void;
}

const ThreatArsenalInformationDrawer: FunctionComponent<Props> = ({
  open,
  onClose,
  threatArsenalAction,
  initialTab,
  onRunTest,
}) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const ability = useAbility();
  const canRunTest = ability.can(ACTIONS.MANAGE, SUBJECTS.ASSESSMENT);
  const canInstall = ability.can(ACTIONS.MANAGE, SUBJECTS.THREAT_ARSENALS);
  const {
    tab,
    setTab,
    showVersions,
    versions,
    counts,
    usages,
    openVersion,
    reloadUsages,
    shownId,
    show,
    installed,
    shownAction,
    details,
    loading,
    notInstalled,
    notInstalledVersion,
    shownCatalogueVersion,
    toMove,
    installing,
    install,
  } = useActionDrawer(open, threatArsenalAction, initialTab);
  const shownRevoked = isShownRevoked(shownAction);
  const payloadTabs: Record<string, () => ReactNode> = {
    versions: () => (
      <PayloadVersionsTab
        versions={versions}
        counts={counts}
        usages={usages}
        onOpen={openVersion}
        onMoved={reloadUsages}
        notInstalled={notInstalled}
        focusMove={initialTab === 'move' || initialTab === 'saved'}
        saved={initialTab === 'saved'}
        installing={installing}
        onInstall={canInstall ? install : undefined}
      />
    ),
    history: () => <PayloadHistoryTab actionId={threatArsenalAction?.injector_contract_id ?? ''} />,
  };
  const payloadTab = showVersions ? payloadTabs[tab] : undefined;

  // Only payload-based contracts produce a payload object (execution/arguments/
  // cleanup sections). Expectations are passed separately so injector-based
  // contracts without a payload still display them.
  const selectedPayload: Payload | null
    = details && threatArsenalAction?.action_payload ? toPayload(details) : null;

  const renderOverview = () => {
    if (notInstalledVersion) {
      return shownCatalogueVersion && (
        <>
          <Alert
            style={{ marginBottom: theme.spacing(2) }}
            severity="info"
            title={t('This version is not installed')}
            action={canInstall && (
              <Button priority="secondary" size="sm" loading={installing === notInstalledVersion} onClick={() => install(notInstalledVersion)}>{t('Install')}</Button>
            )}
          />
          <CatalogPayloadVersionPreview version={shownCatalogueVersion} />
        </>
      );
    }
    return shownAction && (
      <>
        {installed?.payload_revoked && (
          <div style={{ marginBottom: theme.spacing(2) }}>
            <PayloadRevocationBanner version={installed} />
          </div>
        )}
        <ThreatArsenalActionOverview
          action={details?.action_labels
            ? {
                ...shownAction,
                action_labels: details.action_labels,
              }
            : shownAction}
          payload={selectedPayload}
          expectations={details?.action_expectations}
          expectationDetails={details?.action_expectation_details}
          expectedSecurityPlatforms={details?.action_expected_security_platforms}
          providing={details?.action_providing}
          loading={loading}
          toMove={toMove}
        />
      </>
    );
  };

  return (
    <Drawer
      open={open}
      handleClose={onClose}
      title={t('Action information')}
      headerActions={canRunTest && onRunTest && shownAction && !shownRevoked && (
        <Button startIcon={<PlayArrowOutlined fontSize="small" />} onClick={() => onRunTest(shownAction)}>{t('Run a test')}</Button>
      )}
    >
      {threatArsenalAction == null ? <></> : (
        <>
          {showVersions && (
            <Tabs value={tab} onValueChange={setTab} panels="external">
              <TabsList actions={tab === 'overview' && !!versions?.length && (
                <PayloadVersionSelect value={shownId} versions={versions} notInstalled={notInstalled} onChange={show} />
              )}
              >
                <TabsTrigger value="overview">{t('Overview')}</TabsTrigger>
                <TabsTrigger value="versions">{t('Versions')}</TabsTrigger>
                <TabsTrigger value="history">{t('History')}</TabsTrigger>
              </TabsList>
            </Tabs>
          )}
          <div style={{ marginTop: showVersions ? theme.spacing(2) : 0 }}>
            {payloadTab ? payloadTab() : renderOverview()}
          </div>
        </>
      )}
    </Drawer>
  );
};

export default ThreatArsenalInformationDrawer;
