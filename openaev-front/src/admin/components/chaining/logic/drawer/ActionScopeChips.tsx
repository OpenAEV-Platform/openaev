import { Chip, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { GroupsOutlined, InfoOutlined, LanguageOutlined, LanOutlined, RouterOutlined } from '@mui/icons-material';
import { Box, Typography } from '@mui/material';

import { useFormatter } from '../../../../../components/i18n';
import type { ScopeAssetOutput, ScopeTeamOutput } from '../../../../../utils/api-types';
import InjectFormSection from '../../../common/injects/form/InjectFormSection';
import type { ScopeCsvRule, ScopeCsvType } from '../../scope-rules-csv';

interface ActionScopeChipsProps {
  isPayload: boolean;
  /** Assets this action targets (empty when the contract is not asset-centric). */
  assets: ScopeAssetOutput[];
  /** Teams this action targets (empty when the contract is not team-centric). */
  teams?: ScopeTeamOutput[];
  /** When true, the action targets every team; a single "All teams" chip is shown instead. */
  allTeams?: boolean;
  /** Allowlisted domain / IP / subnet scope rules; shown only for external injectors (not payloads). */
  manualTargets?: ScopeCsvRule[];
}

const MANUAL_TARGET_ICONS: Record<ScopeCsvType, typeof LanguageOutlined> = {
  DOMAIN: LanguageOutlined,
  IP: RouterOutlined,
  IP_SUBNET: LanOutlined,
};

const ActionScopeChips = ({ isPayload, assets, teams = [], allTeams = false, manualTargets = [] }: ActionScopeChipsProps) => {
  const { t } = useFormatter();

  const title = isPayload ? t('Initial Source Assets') : t('Initial Target');
  const tooltip = isPayload
    ? t('Additional endpoints may be included during simulation based on real decision logic.')
    : t('Additional targets may be included during simulation based on real decision logic.');
  const emptyLabel = isPayload ? t('No assets in the allow list.') : t('No targets configured.');

  // Payloads run on implants: only external injectors receive the scope's domains and IPs.
  const shownManualTargets = isPayload ? [] : manualTargets;
  const hasTargets = assets.length > 0 || shownManualTargets.length > 0 || allTeams || teams.length > 0;

  return (
    <InjectFormSection
      title={title}
      titleAdornment={(
        <Tooltip>
          <TooltipTrigger asChild>
            <InfoOutlined fontSize="small" color="info" />
          </TooltipTrigger>
          {tooltip && <TooltipContent>{tooltip}</TooltipContent>}
        </Tooltip>
      )}
    >
      {hasTargets ? (
        <Box sx={{
          display: 'flex',
          flexWrap: 'wrap',
          gap: 0.5,
        }}
        >
          {assets.map(asset => (
            <Chip key={`asset-${asset.asset_id ?? ''}`} label={asset.asset_name ?? ''} />
          ))}
          {shownManualTargets.map(({ type, value }) => {
            const Icon = MANUAL_TARGET_ICONS[type];
            return <Chip key={`manual-${value}`} startIcon={<Icon />} label={value} />;
          })}
          {allTeams ? (
            <Chip key="team-all" startIcon={<GroupsOutlined />} label={t('All teams')} />
          ) : (
            teams.map(team => (
              <Chip
                key={`team-${team.team_id ?? ''}`}
                startIcon={<GroupsOutlined />}
                label={team.team_name ?? ''}
              />
            ))
          )}
        </Box>
      ) : (
        <Typography
          variant="body2"
          sx={{ color: 'text.secondary' }}
        >
          {emptyLabel}
        </Typography>
      )}
    </InjectFormSection>
  );
};

export default ActionScopeChips;
