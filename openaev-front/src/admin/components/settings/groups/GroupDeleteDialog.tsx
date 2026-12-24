import { DialogContentText } from '@mui/material';
import { type FunctionComponent } from 'react';

import DialogConfirmation from '../../../../components/common/DialogConfirmation';
import { useFormatter } from '../../../../components/i18n';
import { type UserOutput } from '../../../../utils/api-types';

type Member = Pick<UserOutput, 'user_id' | 'user_email' | 'user_firstname' | 'user_lastname' | 'user_type'>;

interface Props {
  open: boolean;
  groupName: string;
  /** `null` while the members are loading, or when they could not be loaded: no deletion is offered. */
  members: Member[] | null;
  /** Confirmation of a group that holds no service account. */
  confirmationText: string;
  /** Tone of the delete button of that confirmation. */
  confirmationColor?: 'primary' | 'error';
  onClose: () => void;
  onDelete: () => void | Promise<void>;
}

const GroupDeleteDialog: FunctionComponent<Props> = ({ open, groupName, members, confirmationText, confirmationColor, onClose, onDelete }) => {
  const { t } = useFormatter();
  const serviceAccounts = (members ?? []).filter(member => member.user_type === 'SERVICE');
  const hasServiceAccounts = serviceAccounts.length > 0;
  const message = hasServiceAccounts
    ? t('Deleting {name} will stop the integrations that use it. They will no longer be able to connect.', { name: groupName })
    : confirmationText;

  return (
    <DialogConfirmation
      open={open}
      handleClose={onClose}
      handleSubmit={members ? onDelete : null}
      title={hasServiceAccounts ? t('Integrations affected') : undefined}
      text={message}
      extraContent={hasServiceAccounts && (
        <ul>
          {serviceAccounts.map(account => (
            <li key={account.user_id}>
              <DialogContentText component="span">
                {[account.user_firstname, account.user_lastname].filter(Boolean).join(' ') || account.user_email}
              </DialogContentText>
            </li>
          ))}
        </ul>
      )}
      submitLabel={hasServiceAccounts ? t('Delete anyway') : t('Delete')}
      submitColor={hasServiceAccounts ? 'error' : confirmationColor}
    />
  );
};

export default GroupDeleteDialog;
