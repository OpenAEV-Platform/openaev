import { IconButton, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { AddModeratorOutlined, InventoryOutlined, SmartToyOutlined } from '@mui/icons-material';
import { Box, Typography } from '@mui/material';
import { alpha, useTheme } from '@mui/material/styles';
import { useContext } from 'react';

import ButtonPopover from '../../../../../components/common/ButtonPopover';
import Paper from '../../../../../components/common/Paper';
import { useFormatter } from '../../../../../components/i18n';
import { OpenCtiRowMark } from '../../../../../components/xtm/XtmPivot';
import type { InjectResultOverviewOutput, InjectTarget } from '../../../../../utils/api-types';
import { useAbility } from '../../../../../utils/permissions/permissionsContext';
import { ACTIONS, INHERITED_CONTEXT, SUBJECTS } from '../../../../../utils/permissions/types';
import { computeInjectExpectationLabel, computeStatusStyle } from '../../../../../utils/statusUtils';
import { emptyFilled } from '../../../../../utils/String';
import { isAssets } from '../../../../../utils/target/TargetUtils';
import { tint } from '../../../../../utils/tint';
import { PermissionsContext } from '../../../common/Context';
import { expectationTypeIcon } from '../../../common/ExpectationIconByType';
import type { InjectExpectationsStore } from '../../../common/injects/expectations/Expectation';
import { isAgentExpectation, isAssetExpectation, isAssetGroupExpectation, isManualExpectation, isPlayerExpectation, isTechnicalExpectation, useIsManuallyUpdatable } from '../../../common/injects/expectations/ExpectationUtils';
import toAgentHijackingOutcome from '../agentHijackingOutcome';
import InjectExpectationContext from '../context/InjectExpectationContext';
import ExpirationChip from '../ExpirationChip';
import InjectExpectationAggregatedAgentsView from './InjectExpectationAggregatedAgentsView';
import InjectExpectationResultList from './InjectExpectationResultList';
import StatusPill from './StatusPill';

interface Props {
  inject: InjectResultOverviewOutput;
  injectExpectation: InjectExpectationsStore;
  isAgentless: boolean;
  target: InjectTarget;
}

// Forensic metadata keys stamped by the phishing tracking backend
// (PhishingTrackingService) on the result of a step the moment it flips to
// "fell for it": where the triggering request came from (IP / user agent),
// how long after delivery it landed, and - when the evidence points that way -
// a "likely automated" hint. The load-bearing signal for telling a mail
// security scanner (Microsoft Safe Links, image pre-fetchers...) apart from a
// real recipient. Shared string keys - never change one side alone.
const PHISHING_SOURCE_IP_KEY = 'phishing_source_ip';
const PHISHING_SOURCE_USER_AGENT_KEY = 'phishing_source_user_agent';
const PHISHING_SOURCE_DELAY_KEY = 'phishing_source_delay';
const PHISHING_SOURCE_AUTOMATION_KEY = 'phishing_source_automation';
// Machine-readable severity of the automation hint ("likely" for pure scanner
// signatures and impossibly-fast hits, "possible" for dual-use image proxies
// that also carry genuine opens). The chip label keys off this value - never
// off the human-readable hint text, whose wording is free to evolve.
const PHISHING_SOURCE_AUTOMATION_LEVEL_KEY = 'phishing_source_automation_level';
const AUTOMATION_LEVEL_POSSIBLE = 'possible';

const InjectExpectationCard = ({ inject, injectExpectation, isAgentless, target }: Props) => {
  const { t, nsdt } = useFormatter();
  const theme = useTheme();
  const ability = useAbility();
  const { permissions, inherited_context } = useContext(PermissionsContext);

  const { onOpenDeleteInjectExpectationResult, onOpenEditInjectExpectationResultResult } = useContext(InjectExpectationContext);

  // Hooks must be called at top level - not in JSX or conditionally
  const isManuallyUpdatable = useIsManuallyUpdatable(injectExpectation);

  const statusResult = computeInjectExpectationLabel(injectExpectation.inject_expectation_status, injectExpectation.inject_expectation_type);
  const statusColor = computeStatusStyle(injectExpectation.inject_expectation_status).color;

  // Neutral brand accent for the expectation type icon tile. The expectation
  // TYPE must never be colored with status hues (green/orange/red), which read
  // as pass/fail and are misleading here - the icon shape already conveys the
  // type; the status/score chips are the only place status colors belong.
  const accent = theme.palette.primary.main;
  const TypeIcon = expectationTypeIcon(injectExpectation.inject_expectation_type);

  const getLabelOfValidationType = (): string => {
    if (isTechnicalExpectation(injectExpectation.inject_expectation_type)) {
      let entityName;
      if (isAgentExpectation(injectExpectation)) {
        entityName = 'agent';
      } else if (isAssetExpectation(injectExpectation)) {
        entityName = 'agent';
      } else if (isAssetGroupExpectation(injectExpectation)) {
        entityName = 'asset';
      }
      return injectExpectation.inject_expectation_group
        ? t(`At least one ${entityName} (per group) must validate the expectation`)
        : t(`All ${entityName}s (per group) must validate the expectation`);
    } else {
      return injectExpectation.inject_expectation_group
        ? t('At least one player (per team) must validate the expectation')
        : t('All players (per team) must validate the expectation');
    }
  };

  const canManage = ability.can(ACTIONS.MANAGE, SUBJECTS.ASSESSMENT)
    || (inherited_context === INHERITED_CONTEXT.NONE && ability.can(ACTIONS.MANAGE, SUBJECTS.RESOURCE, inject.inject_id))
    || permissions.canManage;

  // Human-step outcomes (manual/article/challenge): the technical result list
  // below only renders for DETECTION/PREVENTION/VULNERABILITY, so without this
  // block a phishing step that flipped red gives the analyst no clue WHY. Each
  // message-bearing result is surfaced with its timestamp and, when the backend
  // stamped them, the forensic origin of the triggering request.
  const manualOutcomes = isManualExpectation(injectExpectation.inject_expectation_type)
    ? (injectExpectation.inject_expectation_results ?? []).filter(result => (result.result ?? '').trim().length > 0)
    : [];

  const showMissingSecurityPlatformMessage = injectExpectation.inject_expectation_collector_missing_at_init;

  // A failed technical expectation on an asset is the moment an analyst wants the OpenCTI
  // knowledge of that asset (sightings, related threats): the mark appears only when the
  // connected OpenCTI holds the asset (System by name, or a Hostname / IP observable).
  const investigateAssetKey = injectExpectation.inject_expectation_status === 'FAILED'
    && isTechnicalExpectation(injectExpectation.inject_expectation_type)
    && isAssets(target)
    ? target.target_name
    : undefined;

  const firstResult = injectExpectation.inject_expectation_results?.[0] ?? null;
  const entries = [{
    label: t('Update'),
    action: () => onOpenEditInjectExpectationResultResult(firstResult, injectExpectation),
    disabled: false,
    userRight: canManage,
  },
  {
    label: t('Delete'),
    action: () => onOpenDeleteInjectExpectationResult(firstResult, injectExpectation),
    disabled: !firstResult,
    userRight: canManage,
  }];

  return (
    <Paper>
      <div style={{
        display: 'flex',
        alignItems: 'center',
        gap: theme.spacing(1.5),
      }}
      >
        {/* Type icon tile */}
        <Box
          aria-hidden
          sx={{
            width: 32,
            height: 32,
            flexShrink: 0,
            borderRadius: 1,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            backgroundColor: alpha(accent, 0.12),
          }}
        >
          <TypeIcon sx={{
            fontSize: 18,
            color: accent,
          }}
          />
        </Box>

        {/* Name + type label */}
        <div style={{
          flex: 1,
          minWidth: 0,
        }}
        >
          <Typography
            sx={{
              fontSize: 13,
              fontWeight: 600,
              minWidth: 0,
              whiteSpace: 'nowrap',
              overflow: 'hidden',
              textOverflow: 'ellipsis',
            }}
          >
            {injectExpectation.inject_expectation_name}
          </Typography>
          <Typography
            sx={{
              fontSize: 11,
              textTransform: 'uppercase',
              letterSpacing: '0.08em',
              color: 'text.secondary',
              fontFamily: theme.typography.h1.fontFamily,
              whiteSpace: 'nowrap',
            }}
          >
            {t(`TYPE_${injectExpectation.inject_expectation_type}`)}
          </Typography>
        </div>

        {/* Status + score, aligned as one unit */}
        <div style={{
          marginLeft: 'auto',
          display: 'flex',
          alignItems: 'center',
          gap: theme.spacing(1),
        }}
        >
          {statusResult && (
            <StatusPill
              label={t(statusResult)}
              status={injectExpectation.inject_expectation_status}
              celebration={injectExpectation.inject_expectation_type === 'AGENT_HIJACKING' ? toAgentHijackingOutcome(statusResult) : undefined}
            />
          )}
          {investigateAssetKey && (
            <OpenCtiRowMark kind="assets" objectKey={investigateAssetKey} label="Investigate in OpenCTI" />
          )}
          {injectExpectation.inject_expectation_score !== null && (
            <Tooltip>
              <TooltipTrigger asChild>
                <Box
                  component="span"
                  sx={{
                    minWidth: 34,
                    height: 22,
                    borderRadius: 1,
                    paddingInline: 0.75,
                    display: 'inline-flex',
                    alignItems: 'center',
                    justifyContent: 'center',
                    backgroundColor: tint(statusColor, 12),
                    color: statusColor,
                    fontSize: 12,
                    fontWeight: 700,
                    fontVariantNumeric: 'tabular-nums',
                  }}
                >
                  {injectExpectation.inject_expectation_score}
                </Box>
              </TooltipTrigger>
              <TooltipContent>{t('Score')}</TooltipContent>
            </Tooltip>
          )}
          {injectExpectation.inject_expectation_score === null && injectExpectation.inject_expectation_created_at && (
            <ExpirationChip
              expirationTime={injectExpectation.inject_expiration_time}
              startDate={injectExpectation.inject_expectation_created_at}
            />
          )}
        </div>

        {/* Create expectation result */}
        {isManuallyUpdatable && canManage && (
          <>
            {isManualExpectation(injectExpectation.inject_expectation_type)
              && (injectExpectation.inject_expectation_score != null) ? (
                  <ButtonPopover entries={entries} variant="icon" />
                ) : (
                  <Tooltip>
                    <TooltipTrigger asChild>
                      <IconButton
                        icon={isTechnicalExpectation(injectExpectation.inject_expectation_type)
                          ? <AddModeratorOutlined color="primary" fontSize="medium" />
                          : <InventoryOutlined color="primary" fontSize="medium" />}
                        aria-label={t('Add')}
                        onClick={() => onOpenEditInjectExpectationResultResult(null, injectExpectation)}
                        priority="tertiary"
                        size="sm"
                      />
                    </TooltipTrigger>
                    <TooltipContent>{t('Add a result')}</TooltipContent>
                  </Tooltip>
                )}
          </>
        )}
      </div>
      {(!isAgentExpectation(injectExpectation) && !isAssetExpectation(injectExpectation) && !isPlayerExpectation(injectExpectation))
        && (
          <div style={{
            display: 'flex',
            alignItems: 'baseline',
            gap: theme.spacing(1),
            marginTop: theme.spacing(1),
          }}
          >
            <Typography
              sx={{
                fontSize: 11,
                textTransform: 'uppercase',
                letterSpacing: '0.08em',
                color: 'text.secondary',
                fontFamily: theme.typography.h1.fontFamily,
                whiteSpace: 'nowrap',
              }}
            >
              {t('Validation rule:')}
            </Typography>
            <Typography sx={{ fontSize: 13 }}>{emptyFilled(getLabelOfValidationType())}</Typography>
          </div>
        )}

      {manualOutcomes.length > 0 && (
        <div style={{
          display: 'flex',
          flexDirection: 'column',
          gap: theme.spacing(0.75),
          marginTop: theme.spacing(1),
        }}
        >
          {manualOutcomes.map((result, index) => {
            const metadata = result.metadata ?? {};
            const sourceIp = metadata[PHISHING_SOURCE_IP_KEY];
            const sourceUserAgent = metadata[PHISHING_SOURCE_USER_AGENT_KEY];
            const sourceDelay = metadata[PHISHING_SOURCE_DELAY_KEY];
            const sourceAutomation = metadata[PHISHING_SOURCE_AUTOMATION_KEY];
            const automationLabel = metadata[PHISHING_SOURCE_AUTOMATION_LEVEL_KEY] === AUTOMATION_LEVEL_POSSIBLE
              ? t('Possibly automated')
              : t('Likely automated');
            const hasOrigin = Boolean(sourceIp || sourceUserAgent || sourceDelay);
            return (
              <div
                key={`${result.sourceId ?? 'outcome'}-${index}`}
                style={{
                  display: 'flex',
                  flexDirection: 'column',
                  gap: theme.spacing(0.25),
                }}
              >
                <div style={{
                  display: 'flex',
                  alignItems: 'baseline',
                  gap: theme.spacing(1),
                  flexWrap: 'wrap',
                }}
                >
                  <Typography
                    sx={{
                      fontSize: 11,
                      textTransform: 'uppercase',
                      letterSpacing: '0.08em',
                      color: 'text.secondary',
                      fontFamily: theme.typography.h1.fontFamily,
                      whiteSpace: 'nowrap',
                    }}
                  >
                    {t('Outcome:')}
                  </Typography>
                  <Typography sx={{ fontSize: 13 }}>{result.result}</Typography>
                  {result.date && (
                    <Typography sx={{
                      fontSize: 11,
                      color: 'text.secondary',
                    }}
                    >
                      {nsdt(result.date)}
                    </Typography>
                  )}
                </div>
                {(hasOrigin || sourceAutomation) && (
                  <div style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: theme.spacing(1),
                    flexWrap: 'wrap',
                  }}
                  >
                    {hasOrigin && (
                      <Typography
                        sx={{
                          fontSize: 11,
                          textTransform: 'uppercase',
                          letterSpacing: '0.08em',
                          color: 'text.secondary',
                          fontFamily: theme.typography.h1.fontFamily,
                          whiteSpace: 'nowrap',
                        }}
                      >
                        {t('Origin:')}
                      </Typography>
                    )}
                    {sourceIp && (
                      <Tooltip>
                        <TooltipTrigger asChild>
                          <Typography
                            component="span"
                            sx={{
                              fontSize: 12,
                              fontFamily: 'Consolas, monaco, monospace',
                            }}
                          >
                            {sourceIp}
                          </Typography>
                        </TooltipTrigger>
                        {(sourceUserAgent ?? '') && <TooltipContent>{sourceUserAgent ?? ''}</TooltipContent>}
                      </Tooltip>
                    )}
                    {!sourceIp && sourceUserAgent && (
                      <Tooltip>
                        <TooltipTrigger asChild>
                          <Typography
                            component="span"
                            sx={{
                              fontSize: 12,
                              fontFamily: 'Consolas, monaco, monospace',
                              maxWidth: 260,
                              whiteSpace: 'nowrap',
                              overflow: 'hidden',
                              textOverflow: 'ellipsis',
                            }}
                          >
                            {sourceUserAgent}
                          </Typography>
                        </TooltipTrigger>
                        {sourceUserAgent && <TooltipContent>{sourceUserAgent}</TooltipContent>}
                      </Tooltip>
                    )}
                    {sourceDelay && (
                      <Typography sx={{
                        fontSize: 12,
                        color: 'text.secondary',
                      }}
                      >
                        {sourceDelay}
                      </Typography>
                    )}
                    {sourceAutomation && (
                      <Tooltip>
                        <TooltipTrigger asChild>
                          <Box
                            component="span"
                            sx={{
                              display: 'inline-flex',
                              alignItems: 'center',
                              gap: 0.5,
                              height: 20,
                              paddingInline: 0.75,
                              borderRadius: 1,
                              backgroundColor: alpha(theme.palette.warning.main, 0.12),
                              color: theme.palette.warning.main,
                              fontSize: 11,
                              fontWeight: 700,
                            }}
                          >
                            <SmartToyOutlined sx={{ fontSize: 13 }} />
                            {automationLabel}
                          </Box>
                        </TooltipTrigger>
                        {sourceAutomation && <TooltipContent>{sourceAutomation}</TooltipContent>}
                      </Tooltip>
                    )}
                  </div>
                )}
              </div>
            );
          })}
        </div>
      )}

      {
        // If endpoint with agents, show the aggregated security-platform results of the endpoint
        // (union of the agents' results, answered results preferred); the per-agent detail is
        // surfaced in a per-line "i" tooltip rather than a heavy expandable table. Else show the
        // injects expectations for the selected target (agents, endpoints agentless,...)
        (isAssets(target) && !isAgentless) ? (
          isTechnicalExpectation(injectExpectation.inject_expectation_type)
          && (injectExpectation.inject_expectation_results?.length ?? 0) > 0 && (
            <InjectExpectationAggregatedAgentsView
              inject={inject}
              injectExpectation={injectExpectation}
              expectationType={injectExpectation.inject_expectation_type}
              target={target}
            />
          )
        ) : (
          // Asset-group expectations show their result list too: their verdict carries a real
          // source attribution (e.g. the Nuclei security platform) that must be visible at the
          // group level, not only on the child assets.
          (isTechnicalExpectation(injectExpectation.inject_expectation_type) && (injectExpectation.inject_expectation_results?.length ?? 0) > 0)
          && (
            <InjectExpectationResultList
              injectExpectation={injectExpectation}
              injectExpectationResults={injectExpectation.inject_expectation_results ?? []}
              injectExpectationAgent={injectExpectation.inject_expectation_agent}
              injectorContractPayload={inject.inject_injector_contract?.injector_contract_payload}
              injectType={inject.inject_type}
            />
          )
        )
      }

      {showMissingSecurityPlatformMessage && (
        <Box sx={{
          display: 'flex',
          alignItems: 'center',
          gap: 1,
          marginTop: 2,
          color: 'text.secondary',
        }}
        >
          <AddModeratorOutlined sx={{ fontSize: 18 }} />
          <Typography variant="body2">
            {t('No automated security platform detected')}
          </Typography>
        </Box>
      )}
    </Paper>
  );
};

export default InjectExpectationCard;
