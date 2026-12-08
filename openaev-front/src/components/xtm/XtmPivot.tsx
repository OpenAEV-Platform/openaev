import { type FunctionComponent } from 'react';

import { type CounterpartKindPath } from '../../actions/xtm/counterpart-actions';
import octiMask from '../../static/images/xtm/xtm-mark-opencti.svg';
import { useAbility } from '../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../utils/permissions/types';
import { useFormatter } from '../i18n';
import { OPENCTI_FACT_LABELS } from './counterpartFacts';
import { type CounterpartAnswer } from './counterpartStore';
import { withSourceLink } from './sourcedCounterpart';
import useCounterpart, { OPENCTI_PRODUCT } from './useCounterpart';
import CounterpartEmblem, { EMBLEM_FOUND, EMBLEM_GLYPH_SIZE, EMBLEM_MUTED, MaskedEmblem } from './XtmEmblem';
import { PivotPreview, PivotTeaser } from './XtmPivotPreview';
import CounterpartRowMark from './XtmRowMark';

// One visual language for every cross-platform pivot of OpenAEV (contract v3, Sam, 22 Nov 2026,
// the same in OpenCTI and OpenCRQ): an icon-only emblem per counterpart product in every hero and
// header (CounterpartEmblem: found, not found, not connected), and a 16 px mark on a list row only
// when the counterpart is found.

// The OpenCTI connection of a tenant is deployment configuration (openaev.xtm.opencti.{tenant}.*),
// so the emblem of a configurer opens its documentation page.
export const CONNECT_OPENCTI_DOC_URL = 'https://docs.openaev.io/latest/integrations/xtm-suite/xtm-suite-connector/';

/** The OpenCTI glyph in the theme primary, the one colour of every found emblem (Sam, 22 Nov 2026). */
export const ProductMark: FunctionComponent<{
  size?: number;
  muted?: boolean;
}> = ({ size = EMBLEM_GLYPH_SIZE, muted = false }) => (
  <MaskedEmblem maskUrl={octiMask} size={size} color={muted ? EMBLEM_MUTED : EMBLEM_FOUND} />
);

const useCanConfigure = () => {
  const ability = useAbility();
  return ability.can(ACTIONS.MANAGE, SUBJECTS.TENANT_SETTINGS);
};

/** Not connected: the preview of what OpenCTI would show here, and the next step for this user. */
const OpenCtiTeaser: FunctionComponent<{ canConfigure: boolean }> = ({ canConfigure }) => {
  const { t } = useFormatter();
  return (
    <PivotTeaser
      mark={<ProductMark size={16} muted />}
      productName="OpenCTI"
      labels={OPENCTI_FACT_LABELS}
      pitch={t('Connect OpenCTI to see the reports and intelligence on this object.')}
      next={canConfigure ? t('Open the connection guide to connect OpenCTI.') : t('Ask an administrator to connect OpenCTI to see this object there.')}
    />
  );
};

interface PivotProps {
  kind: CounterpartKindPath;
  objectKey: string | null | undefined;
  /** The object's source link (an asset's external reference): found from it first. */
  sourceUrl?: string | null;
}

/** The preview of an OpenCTI match: what the click opens, with the facts OpenCTI answered. */
export const OpenCtiMatchPreview: FunctionComponent<{ answer: CounterpartAnswer }> = ({ answer }) => {
  const { t } = useFormatter();
  return (
    <PivotPreview
      mark={<ProductMark size={16} />}
      productName="OpenCTI"
      entityType={answer.counterpart?.counterpart_entity_type}
      name={answer.counterpart?.counterpart_name}
      facts={answer.counterpart?.counterpart_facts}
      labels={OPENCTI_FACT_LABELS}
      action={t('See the reports, relationships and context of this object in OpenCTI.')}
    />
  );
};

/** Renders the answer once loaded as the icon-only emblem of contract v3; tests drive every state. */
export const OpenCtiPivotView: FunctionComponent<{ answer: CounterpartAnswer }> = ({ answer }) => {
  const { t } = useFormatter();
  const canConfigure = useCanConfigure();
  return (
    <CounterpartEmblem
      answer={answer}
      maskUrl={octiMask}
      labels={{
        open: t('Open in OpenCTI'),
        connect: t('Connect OpenCTI'),
        notConnected: t('OpenCTI is not connected'),
        notFound: t('Not found in OpenCTI'),
        notFoundHint: t('OpenCTI holds it once a connector or an analyst creates it there.'),
        unavailable: t('OpenCTI is unavailable'),
        unavailableHint: t('OpenCTI did not answer this time. The pivot comes back on its own.'),
      }}
      preview={<OpenCtiMatchPreview answer={answer} />}
      teaser={<OpenCtiTeaser canConfigure={canConfigure} />}
      connectUrl={canConfigure ? CONNECT_OPENCTI_DOC_URL : undefined}
      testId="xtm-pivot"
    />
  );
};

/**
 * Hero action: the OpenCTI emblem, in the state of the counterpart. An object imported from OpenCTI
 * (its source link points into the connected OpenCTI) is found from that link first.
 */
const OpenCtiPivotLookup: FunctionComponent<PivotProps> = ({ kind, objectKey, sourceUrl }) => {
  const answer = useCounterpart(kind, objectKey, OPENCTI_PRODUCT);
  return <OpenCtiPivotView answer={withSourceLink(answer, sourceUrl)} />;
};

interface RowMarkProps extends PivotProps {
  label?: string;
  reserveSlot?: boolean;
}

/**
 * List-row mark (contract v3, rule 6): the OpenCTI mark through the shared CounterpartRowMark. The
 * label names the action ("Investigate in OpenCTI" on a collected alert), "Open in OpenCTI" by default.
 */
const OpenCtiRowMarkLookup: FunctionComponent<RowMarkProps> = ({ kind, objectKey, sourceUrl, label = 'Open in OpenCTI', reserveSlot = false }) => {
  const { t } = useFormatter();
  const answer = withSourceLink(useCounterpart(kind, objectKey, OPENCTI_PRODUCT), sourceUrl);
  return (
    <CounterpartRowMark
      answer={answer}
      label={t(label)}
      mark={<ProductMark size={16} />}
      preview={<OpenCtiMatchPreview answer={answer} />}
      testId="xtm-row-mark"
      slotTestId="xtm-row-mark-slot"
      reserveSlot={reserveSlot}
    />
  );
};

// The pivots are not behind a feature flag (Sam, 23 Nov 2026).
export const OpenCtiRowMark = OpenCtiRowMarkLookup;

export default OpenCtiPivotLookup;
