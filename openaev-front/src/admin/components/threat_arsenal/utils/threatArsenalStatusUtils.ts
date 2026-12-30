import { type ChipSeverity } from '@filigran/design-system';
import { type Theme } from '@mui/material/styles';

import { type ThreatArsenalAction } from '../../../../utils/api-types';

export type PayloadStatus = 'VERIFIED' | 'UNVERIFIED' | 'DEPRECATED' | 'REVOKED';

// From the theme, so both modes get their own shade.
const STATUS_COLOR: Record<PayloadStatus, (theme: Theme) => string> = {
  VERIFIED: theme => theme.palette.success.main,
  UNVERIFIED: theme => theme.palette.warning.main,
  DEPRECATED: theme => theme.palette.text.disabled,
  REVOKED: theme => theme.palette.error.main,
};

export const getStatusColor = (theme: Theme, status: PayloadStatus | string | undefined | null): string => (
  STATUS_COLOR[status as PayloadStatus] ?? STATUS_COLOR.DEPRECATED
)(theme);

export const STATUS_LABEL_MAP: Record<PayloadStatus, string> = {
  VERIFIED: 'Verified',
  UNVERIFIED: 'Unverified',
  DEPRECATED: 'Deprecated',
  REVOKED: 'Revoked',
};

export const STATUS_CHIP_SEVERITY: Record<PayloadStatus, ChipSeverity> = {
  VERIFIED: 'low',
  UNVERIFIED: 'medium',
  DEPRECATED: 'neutral',
  REVOKED: 'critical',
};

export const getStatusLabel = (status: PayloadStatus | string | undefined | null): string | null => {
  if (!status) return null;
  return STATUS_LABEL_MAP[status as PayloadStatus] ?? null;
};

/**
 * An action the Update menu changes: not one of a collector, not an unregistered one, and a Filigran payload
 * only through Customize.
 */
export const isUpdatable = (action: Pick<ThreatArsenalAction, 'action_payload' | 'action_injector_type' | 'action_payload_managed'>) => (
  action.action_payload?.payload_collector_type == null
  && action.action_injector_type != null
  && !action.action_payload_managed
);

/** A revoked payload shows as revoked, whatever status it has. */
export const isShownRevoked = (action: Pick<ThreatArsenalAction, 'action_payload_revoked'> | null) => !!action?.action_payload_revoked;

/** A customized copy of a Filigran payload. */
export const isCustomizedCopy = (action: Pick<ThreatArsenalAction, 'action_payload_customized'> | null) => !!action?.action_payload_customized;

export const getActionStatus = (
  action: Pick<ThreatArsenalAction, 'action_payload' | 'action_payload_revoked'>,
  payloadStatus = action.action_payload?.payload_status,
): PayloadStatus | undefined => (isShownRevoked(action) ? 'REVOKED' : payloadStatus);

// Where the payload comes from: Filigran's catalogue, a copy customized from it, or this platform.
export const getPayloadSourceLabel = (action: Pick<ThreatArsenalAction, 'action_payload_managed' | 'action_payload_customized'>) => {
  if (action.action_payload_managed) return 'Filigran';
  return action.action_payload_customized ? 'Customized' : 'Local';
};
