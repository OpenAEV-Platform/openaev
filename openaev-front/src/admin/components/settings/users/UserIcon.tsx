import { Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { ManageAccounts } from '@mui/icons-material';
import { type SvgIconProps } from '@mui/material';
import { type ComponentType } from 'react';

import { useFormatter } from '../../../../components/i18n';
import { type UserOutput } from '../../../../utils/api-types';
import userTypeLabel from './userTypeLabel';

interface Props {
  user: Pick<UserOutput, 'user_type'>;
  standardIcon: ComponentType<SvgIconProps>;
}

const UserIcon = ({ user, standardIcon }: Props) => {
  const { t } = useFormatter();
  const isServiceAccount = user.user_type === 'SERVICE';
  const label = userTypeLabel(user, t);
  const TypeIcon = isServiceAccount ? ManageAccounts : standardIcon;

  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <TypeIcon color="primary" role="img" aria-label={label} aria-hidden={false} />
      </TooltipTrigger>
      <TooltipContent side="bottom">{label}</TooltipContent>
    </Tooltip>
  );
};

export default UserIcon;
