import { Spinner } from '@filigran/design-system';
import { PersonOutlined } from '@mui/icons-material';
import { Alert, DialogContentText } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent } from 'react';

import DialogConfirmation from '../../../../components/common/DialogConfirmation';
import { useFormatter } from '../../../../components/i18n';
import { type UserOutput } from '../../../../utils/api-types';
import UserIcon from '../users/UserIcon';
import useGroupMembers from './useGroupMembers';

type Member = Pick<UserOutput, 'user_id' | 'user_email' | 'user_firstname' | 'user_lastname' | 'user_type'>;

interface Props {
  open: boolean;
  groupName: string;
  /** Called on each opening: the members may have changed. No deletion is offered until it succeeds. */
  loadMembers: () => Promise<Member[]>;
  /** Confirmation of a group that holds no service account. */
  confirmationText: string;
  /** Tone of the delete button of that confirmation. */
  confirmationColor?: 'primary' | 'error';
  onClose: () => void;
  onDelete: () => void | Promise<void>;
}

const GroupDeleteDialog: FunctionComponent<Props> = ({ open, groupName, loadMembers, confirmationText, confirmationColor, onClose, onDelete }) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const { members, failed } = useGroupMembers(open ? loadMembers : null, [open]);
  const serviceAccounts = (members ?? []).filter(member => member.user_type === 'SERVICE');
  const hasServiceAccounts = serviceAccounts.length > 0;
  return (
    <DialogConfirmation
      open={open}
      handleClose={onClose}
      handleSubmit={members ? onDelete : null}
      title={hasServiceAccounts ? t('Integrations affected') : undefined}
      text={confirmationText}
      richContent={hasServiceAccounts && (
        <DialogContentText>
          {t('Deleting {name} will stop the integrations that use it. They will no longer be able to connect.', { name: <strong>{groupName}</strong> })}
        </DialogContentText>
      )}
      extraContent={(
        <>
          {!members && !failed && (
            <div
              aria-busy
              style={{
                display: 'flex',
                alignItems: 'center',
                gap: theme.spacing(1),
                marginTop: theme.spacing(2),
              }}
            >
              <Spinner size="sm" />
              <DialogContentText component="span">{t('Checking for service accounts...')}</DialogContentText>
            </div>
          )}
          {failed && (
            <Alert severity="error" sx={{ mt: 2 }}>
              {t('Service accounts could not be checked, so this group cannot be deleted. Close this window and try again.')}
            </Alert>
          )}
          {hasServiceAccounts && (
            <>
              <DialogContentText sx={{ mt: 2 }}>
                {t('Service accounts concerned ({count}):', { count: String(serviceAccounts.length) })}
              </DialogContentText>
              {/* No bottom margin: the dialog content already spaces the list from the buttons. */}
              <ul style={{
                listStyle: 'none',
                padding: 0,
                margin: `${theme.spacing(1)} 0 0`,
              }}
              >
                {serviceAccounts.map(account => (
                  <li
                    key={account.user_id}
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      gap: theme.spacing(1),
                    }}
                  >
                    <UserIcon user={account} standardIcon={PersonOutlined} />
                    <DialogContentText component="span">
                      {[account.user_firstname, account.user_lastname].filter(Boolean).join(' ') || account.user_email}
                    </DialogContentText>
                  </li>
                ))}
              </ul>
            </>
          )}
        </>
      )}
      submitLabel={hasServiceAccounts ? t('Delete anyway') : t('Delete')}
      submitColor={hasServiceAccounts ? 'error' : confirmationColor}
    />
  );
};

export default GroupDeleteDialog;
