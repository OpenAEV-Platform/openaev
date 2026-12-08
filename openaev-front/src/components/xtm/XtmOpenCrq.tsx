import { type FunctionComponent } from 'react';

import { type CounterpartKindPath } from '../../actions/xtm/counterpart-actions';
// The OpenCRQ glyph alone (no coloured square ground), painted through a CSS mask in every state.
import ocrqMask from '../../static/images/xtm/xtm-mark-opencrq.svg';
import { useAbility } from '../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../utils/permissions/types';
import { useFormatter } from '../i18n';
import { FACT_LABELS } from './counterpartFacts';
import { type CounterpartAnswer } from './counterpartStore';
import { withSourceLink } from './sourcedCounterpart';
import useCounterpart from './useCounterpart';
import CounterpartEmblem, { EMBLEM_FOUND, EMBLEM_GLYPH_SIZE, EMBLEM_MUTED, MaskedEmblem } from './XtmEmblem';
import { CONNECT_OPENCTI_DOC_URL } from './XtmPivot';
import { PivotPreview, PivotTeaser } from './XtmPivotPreview';
import CounterpartRowMark from './XtmRowMark';

// The OpenCRQ side of the cross-platform pivots, contract v3 (Sam, 22 Nov 2026): the same
// icon-only emblem as the OpenCTI one (XtmPivot), the OpenCRQ mark, and the risk OpenCRQ quantifies
// for the object (the risk scenarios it drives, their annual loss expectancy and, for a CVE, the
// loss avoided by fixing it) in its preview.

export const OPENCRQ_PRODUCT = 'opencrq';
// The OpenCRQ connection of a tenant is deployment configuration (openaev.xtm.opencrq.{tenant}.*),
// documented on the same XTM integration page as the OpenCTI one.
export const CONNECT_OPENCRQ_DOC_URL = CONNECT_OPENCTI_DOC_URL;

/** The OpenCRQ glyph in the theme primary, the one colour of every found emblem (Sam, 22 Nov 2026). */
export const OpenCrqMark: FunctionComponent<{
  size?: number;
  muted?: boolean;
}> = ({ size = EMBLEM_GLYPH_SIZE, muted = false }) => (
  <MaskedEmblem maskUrl={ocrqMask} size={size} color={muted ? EMBLEM_MUTED : EMBLEM_FOUND} />
);

/** Not connected: the preview of what OpenCRQ would show here, and the next step for this user. */
const OpenCrqTeaser: FunctionComponent<{ canConfigure: boolean }> = ({ canConfigure }) => {
  const { t } = useFormatter();
  return (
    <PivotTeaser
      mark={<OpenCrqMark size={16} muted />}
      productName="OpenCRQ"
      labels={FACT_LABELS}
      pitch={t('Connect OpenCRQ to see the financial impact of this object: its annual loss and the loss avoided by fixing it.')}
      next={canConfigure ? t('Open the connection guide to connect OpenCRQ.') : t('Ask an administrator to connect OpenCRQ to see this object there.')}
    />
  );
};

/** The preview of an OpenCRQ match: the financial impact the click opens. */
export const OpenCrqMatchPreview: FunctionComponent<{ answer: CounterpartAnswer }> = ({ answer }) => {
  const { t } = useFormatter();
  return (
    <PivotPreview
      mark={<OpenCrqMark size={16} />}
      productName="OpenCRQ"
      entityType={answer.counterpart?.counterpart_entity_type}
      name={answer.counterpart?.counterpart_name}
      facts={answer.counterpart?.counterpart_facts}
      labels={FACT_LABELS}
      action={t('See the financial impact of this object and the risk scenarios it drives in OpenCRQ.')}
    />
  );
};

/** Renders one answer as the icon-only emblem of contract v3; tests drive every state. */
export const OpenCrqPivotView: FunctionComponent<{ answer: CounterpartAnswer }> = ({ answer }) => {
  const { t } = useFormatter();
  const ability = useAbility();
  const canConfigure = ability.can(ACTIONS.MANAGE, SUBJECTS.TENANT_SETTINGS);
  return (
    <CounterpartEmblem
      answer={answer}
      maskUrl={ocrqMask}
      labels={{
        open: t('Open in OpenCRQ'),
        connect: t('Connect OpenCRQ'),
        notConnected: t('OpenCRQ is not connected'),
        notFound: t('Not found in OpenCRQ'),
        notFoundHint: t('OpenCRQ holds it once a risk scenario or a supporting asset names it.'),
        unavailable: t('OpenCRQ is unavailable'),
        unavailableHint: t('OpenCRQ did not answer this time. The pivot comes back on its own.'),
      }}
      preview={<OpenCrqMatchPreview answer={answer} />}
      teaser={<OpenCrqTeaser canConfigure={canConfigure} />}
      connectUrl={canConfigure ? CONNECT_OPENCRQ_DOC_URL : undefined}
      testId="xtm-crq-pivot"
    />
  );
};

interface PivotProps {
  kind: CounterpartKindPath;
  objectKey: string | null | undefined;
  /** The object's source link (an asset's external reference): found from it first. */
  sourceUrl?: string | null;
}

/** Hero action: the OpenCRQ emblem, in the state of the counterpart (source link first). */
const OpenCrqPivotLookup: FunctionComponent<PivotProps> = ({ kind, objectKey, sourceUrl }) => {
  const answer = useCounterpart(kind, objectKey, OPENCRQ_PRODUCT);
  return <OpenCrqPivotView answer={withSourceLink(answer, sourceUrl)} />;
};

interface RowMarkProps extends PivotProps {
  label?: string;
  reserveSlot?: boolean;
}

/** List-row chip: the OpenCRQ mark through the shared CounterpartRowMark (same contract as OpenCtiRowMark). */
const OpenCrqRowMarkLookup: FunctionComponent<RowMarkProps> = ({
  kind,
  objectKey,
  sourceUrl,
  label = 'Open in OpenCRQ',
  reserveSlot = false,
}) => {
  const { t } = useFormatter();
  const answer = withSourceLink(useCounterpart(kind, objectKey, OPENCRQ_PRODUCT), sourceUrl);
  return (
    <CounterpartRowMark
      answer={answer}
      label={t(label)}
      mark={<OpenCrqMark size={16} />}
      preview={<OpenCrqMatchPreview answer={answer} />}
      testId="xtm-crq-row-mark"
      slotTestId="xtm-crq-row-mark-slot"
      reserveSlot={reserveSlot}
    />
  );
};

// The pivots are not behind a feature flag (Sam, 23 Nov 2026).
export const OpenCrqRowMark = OpenCrqRowMarkLookup;

export default OpenCrqPivotLookup;
