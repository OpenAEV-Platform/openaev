import { createElement, type ReactElement } from 'react';

import DangerZone from '../../../../components/common/tag/DangerZone';

export const PROTECTED_GROUP_MESSAGE = 'This is the administrators group. It can be updated but cannot be deleted.';

/** The name of a group, followed by the Danger Zone chip when the group is protected. */
export const groupNameWithDangerZone = (
  name: string,
  isProtected: boolean | undefined,
  t: (text: string) => string,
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
      createElement(DangerZone, { tooltip: t(PROTECTED_GROUP_MESSAGE) }),
    )
  : name);
