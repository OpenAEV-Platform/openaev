import { createElement, type ReactElement } from 'react';

import DangerZone from './DangerZone';

/**
 * The name of a protected entity followed by the Danger Zone chip, whose tooltip says what cannot be
 * done to it; the name alone when the entity is not protected. One helper for every list showing
 * protected entities (groups, markings, tenants).
 */
const nameWithDangerZone = (
  name: string,
  isProtected: boolean | undefined,
  tooltip: string,
): ReactElement | string => (isProtected
  ? createElement(
      'div',
      {
        style: {
          display: 'flex',
          alignItems: 'center',
          gap: 8,
        },
      },
      name,
      createElement(DangerZone, { tooltip }),
    )
  : name);

export default nameWithDangerZone;
