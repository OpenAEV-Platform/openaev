import { Button, Chip } from '@filigran/design-system';
import { Box } from '@mui/material';
import { type FunctionComponent, useMemo } from 'react';

import { type AttackPatternHelper } from '../../../../actions/attack_patterns/attackpattern-helper';
import type { DomainHelper } from '../../../../actions/domains/domain-helper';
import MarketplaceCard from '../../../../components/common/marketplace/card/MarketplaceCard';
import MarketplaceCardMeta from '../../../../components/common/marketplace/card/MarketplaceCardMeta';
import { useFormatter } from '../../../../components/i18n';
import { useHelper } from '../../../../store';
import { type AttackPattern, type Domain, type ThreatArsenalAction } from '../../../../utils/api-types';
import { useAbility } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import InjectIcon from '../../common/injects/InjectIcon';
import { approvalStatusLabel, approvalStatusSeverity } from '../approval/approvalStatusUtils';
import { type OpenedTab } from '../hook/useOpenedAction';
import ThreatArsenalActionPopover from '../ThreatArsenalActionPopover';
import actionDomains from '../utils/actionDomains';
import { getActionStatus, getPayloadSourceLabel, getStatusLabel, isShownRevoked, type PayloadStatus, STATUS_CHIP_SEVERITY } from '../utils/threatArsenalStatusUtils';
import useThreatArsenalCardBanner from './useThreatArsenalCardBanner';

interface Props {
  action: ThreatArsenalAction;
  // How many injects still run an older version of its payload.
  olderUsages: number;
  onSelect: () => void;
  onUpdate: (result: ThreatArsenalAction, replacedId?: string) => void;
  onDuplicate: (result: ThreatArsenalAction) => void;
  onDelete: () => void;
  onRunTest: () => void;
  onShowVersions: (action: ThreatArsenalAction, tab?: OpenedTab) => void;
}

const ThreatArsenalCard: FunctionComponent<Props> = ({
  action,
  olderUsages,
  onSelect,
  onUpdate,
  onDuplicate,
  onDelete,
  onRunTest,
  onShowVersions,
}) => {
  const { t, tPick, nsd } = useFormatter();
  const canRunTest = useAbility().can(ACTIONS.MANAGE, SUBJECTS.ASSESSMENT);
  const allDomains: Domain[] = useHelper((helper: DomainHelper) => helper.getDomains());
  const primaryDomain = useMemo(() => actionDomains(action, allDomains)[0], [action, allDomains]);
  const attackPatternsMap: Record<string, AttackPattern> = useHelper((helper: AttackPatternHelper) => helper.getAttackPatternsMap());
  const techniques = (action.action_attack_patterns_ids ?? [])
    .map(id => attackPatternsMap[id]?.attack_pattern_external_id)
    .filter((id): id is string => !!id)
    .sort();
  const name = tPick(action.action_labels);
  const revoked = isShownRevoked(action);
  const status = getActionStatus(action);
  const statusLabel = getStatusLabel(status);
  const platforms = action.action_platforms ?? [];
  // Approval and Verified / Unverified / Deprecated are two different things (is it trusted by a
  // second person, does it work): the approval shows next to the status only when it needs attention.
  const approvalStatus = action.action_payload?.payload_approval_status;
  const approvalNeedsAttention = !revoked && (approvalStatus === 'PENDING' || approvalStatus === 'REJECTED' || approvalStatus === 'SUPERSEDED');
  // Payload drafts: not published, not usable; the card still shows the version in use.
  const draftsCount = action.action_payload?.payload_drafts_count ?? 0;
  const banner = useThreatArsenalCardBanner(action, olderUsages, onShowVersions);

  return (
    <MarketplaceCard
      testId="threat-arsenal-card"
      icon={(
        <InjectIcon
          type={
            action.action_payload != null
              ? action.action_payload.payload_collector_type ?? action.action_payload.payload_type
              : action.action_injector_type
          }
          isPayload={action.action_payload != null}
          variant="thumbnail"
        />
      )}
      title={name}
      overline={primaryDomain ? t(primaryDomain.domain_name) : undefined}
      subtitle={action.action_author_name ? `${t('by')} ${action.action_author_name}` : undefined}
      onClick={onSelect}
      banner={banner}
      tags={techniques}
      info={[
        {
          label: t('Version'),
          value: action.action_payload_version ? `v${action.action_payload_version}` : '–',
        },
        {
          label: t('Source'),
          value: action.action_payload ? t(getPayloadSourceLabel(action)) : '–',
        },
        {
          label: t('Updated'),
          value: nsd(action.injector_contract_updated_at),
        },
      ]}
      footerStart={(
        <MarketplaceCardMeta
          status={(statusLabel || approvalNeedsAttention || draftsCount > 0) && (
            <span style={{
              display: 'flex',
              gap: 4,
              minWidth: 0,
            }}
            >
              {statusLabel && <Chip label={t(statusLabel)} severity={STATUS_CHIP_SEVERITY[status as PayloadStatus]} />}
              {approvalNeedsAttention && approvalStatus && <Chip label={t(approvalStatusLabel(approvalStatus))} severity={approvalStatusSeverity(approvalStatus)} />}
              {draftsCount > 0 && <Chip label={draftsCount > 1 ? t('{count} drafts', { count: String(draftsCount) }) : t('Draft')} />}
            </span>
          )}
          platforms={platforms}
        />
      )}
      action={(
        <Box sx={{
          display: 'flex',
          alignItems: 'center',
          gap: 0.5,
        }}
        >
          {canRunTest && !revoked && (
            <Button size="sm" priority="secondary" onClick={onRunTest}>{t('Run a test')}</Button>
          )}
          <ThreatArsenalActionPopover
            action={action}
            onUpdate={onUpdate}
            onDuplicate={onDuplicate}
            onDelete={onDelete}
            onShowVersions={onShowVersions}
          />
        </Box>
      )}
    />
  );
};

export default ThreatArsenalCard;
