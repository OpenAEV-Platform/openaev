import { ManageAccounts } from '@mui/icons-material';
import { type SvgIconProps } from '@mui/material';
import { type ComponentType } from 'react';

import { type UserOutput } from '../../../../utils/api-types';

const getUserTypeIcon = (
  user: Pick<UserOutput, 'user_type'>,
  standardIcon: ComponentType<SvgIconProps>,
): ComponentType<SvgIconProps> => (user.user_type === 'SERVICE' ? ManageAccounts : standardIcon);

export default getUserTypeIcon;
