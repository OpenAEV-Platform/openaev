import { Checkbox, Chip, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { ListItem, ListItemButton, ListItemIcon, ListItemText, Typography } from '@mui/material';
import { type FunctionComponent, type MouseEvent } from 'react';
import { makeStyles } from 'tss-react/mui';

import useBodyItemsStyles from '../../../../components/common/queryable/style/style';
import { useFormatter } from '../../../../components/i18n';
import ItemDomains from '../../../../components/ItemDomains';
import ItemTags from '../../../../components/ItemTags';
import PlatformIcon from '../../../../components/PlatformIcon';
import { type ThreatArsenalAction } from '../../../../utils/api-types';
import InjectIcon from '../../common/injects/InjectIcon';
import PayloadStatusComponent from '../../payloads/PayloadStatusComponent';
import { approvalStatusLabel, approvalStatusSeverity } from '../approval/approvalStatusUtils';
import { type OpenedTab } from '../hook/useOpenedAction';
import ThreatArsenalActionPopover from '../ThreatArsenalActionPopover';
import { isShownRevoked } from '../utils/threatArsenalStatusUtils';
import { THREAT_ARSENAL_LIST_INLINE_STYLES } from './threatArsenalListConfig';

const useStyles = makeStyles()(() => ({ item: { height: 50 } }));

interface Props {
  action: ThreatArsenalAction;
  checked: boolean;
  onSelect: () => void;
  onToggleEntity: (event: MouseEvent<HTMLElement>) => void;
  onUpdate: (result: ThreatArsenalAction, replacedId?: string) => void;
  onDuplicate: (result: ThreatArsenalAction) => void;
  onDelete: () => void;
  onShowVersions: (action: ThreatArsenalAction, tab?: OpenedTab) => void;
}

const ThreatArsenalListRow: FunctionComponent<Props> = ({
  action,
  checked,
  onSelect,
  onToggleEntity,
  onUpdate,
  onDuplicate,
  onDelete,
  onShowVersions,
}) => {
  const { classes } = useStyles();
  const { t, tPick, nsdt } = useFormatter();
  const bodyItemsStyles = useBodyItemsStyles();
  const name = tPick(action.action_labels);
  const revoked = isShownRevoked(action);
  // The approval shows next to the status when it needs attention; payload-less built-in actions have none.
  const approvalStatus = action.action_payload?.payload_approval_status;
  const approvalNeedsAttention = !revoked && (approvalStatus === 'PENDING' || approvalStatus === 'REJECTED' || approvalStatus === 'SUPERSEDED');
  // Payload drafts: not published, not usable; the row still shows the version in use.
  const draftsCount = action.action_payload?.payload_drafts_count ?? 0;

  return (
    <ListItem
      divider
      disablePadding
      secondaryAction={(
        <ThreatArsenalActionPopover
          action={action}
          onUpdate={onUpdate}
          onDuplicate={onDuplicate}
          onDelete={onDelete}
          onShowVersions={onShowVersions}
        />
      )}
    >
      <ListItemButton classes={{ root: classes.item }} onClick={onSelect}>
        <ListItemIcon
          onClick={(event) => {
            event.stopPropagation();
            onToggleEntity(event);
          }}
        >
          <Checkbox
            checked={checked}
            aria-label={name}
          />
        </ListItemIcon>
        <ListItemIcon>
          <InjectIcon
            type={
              action.action_payload != null
                ? action.action_payload.payload_collector_type ?? action.action_payload.payload_type
                : action.action_injector_type
            }
            isPayload={action.action_payload != null}
            variant="list"
          />
        </ListItemIcon>
        <ListItemText
          primary={(
            <div style={bodyItemsStyles.bodyItems}>
              <Tooltip>
                <TooltipTrigger asChild>
                  <div style={{
                    ...bodyItemsStyles.bodyItem,
                    ...THREAT_ARSENAL_LIST_INLINE_STYLES.action_labels,
                  }}
                  >
                    {name}
                  </div>
                </TooltipTrigger>
                {name && <TooltipContent>{name}</TooltipContent>}
              </Tooltip>
              <div style={{
                ...bodyItemsStyles.bodyItem,
                ...THREAT_ARSENAL_LIST_INLINE_STYLES.action_domains,
              }}
              >
                <ItemDomains domains={action.action_domains_ids ?? []} variant="reduced-view" />
              </div>
              <div style={{
                ...bodyItemsStyles.bodyItem,
                ...THREAT_ARSENAL_LIST_INLINE_STYLES.action_platforms,
                display: 'flex',
                alignItems: 'center',
                gap: 6,
              }}
              >
                {(action.action_platforms ?? []).slice(0, 4).map(platform => (
                  <PlatformIcon key={platform} width={18} platform={platform} tooltip />
                ))}
                {(action.action_platforms?.length ?? 0) > 4 && (
                  <Typography variant="caption" sx={{ color: 'text.secondary' }}>
                    {`+${(action.action_platforms?.length ?? 0) - 4}`}
                  </Typography>
                )}
              </div>
              <div style={{
                ...bodyItemsStyles.bodyItem,
                ...THREAT_ARSENAL_LIST_INLINE_STYLES.action_tags,
              }}
              >
                <ItemTags variant="reduced-view" tags={action.action_tags_ids} />
              </div>
              <div style={{
                ...bodyItemsStyles.bodyItem,
                ...THREAT_ARSENAL_LIST_INLINE_STYLES.action_status,
                display: 'flex',
                alignItems: 'center',
                gap: 4,
              }}
              >
                {revoked
                  ? <Chip label={t('Revoked')} severity="critical" />
                  : <PayloadStatusComponent status={action.action_payload?.payload_status} />}
                {approvalNeedsAttention && approvalStatus && <Chip label={t(approvalStatusLabel(approvalStatus))} severity={approvalStatusSeverity(approvalStatus)} />}
                {draftsCount > 0 && <Chip label={draftsCount > 1 ? t('{count} drafts', { count: String(draftsCount) }) : t('Draft')} />}
              </div>
              <Typography
                component="div"
                variant="body2"
                sx={{
                  ...bodyItemsStyles.bodyItem,
                  ...THREAT_ARSENAL_LIST_INLINE_STYLES.action_updated_at,
                  color: 'text.secondary',
                }}
              >
                {nsdt(action.injector_contract_updated_at)}
              </Typography>
            </div>
          )}
        />
      </ListItemButton>
    </ListItem>
  );
};

export default ThreatArsenalListRow;
