import { Spinner } from '@filigran/design-system';
import { Alert, DialogContentText } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent } from 'react';

import DialogConfirmation from '../../../../components/common/DialogConfirmation';
import { useFormatter } from '../../../../components/i18n';
import { type UserOutput } from '../../../../utils/api-types';
import useGroupMembers from './useGroupMembers';

type Member = Pick<UserOutput, 'user_type'>;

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
  const serviceAccountCount = (members ?? []).filter(member => member.user_type === 'SERVICE').length;
  const hasServiceAccounts = serviceAccountCount > 0;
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
            <DialogContentText sx={{ mt: 2 }}>
              {t('Number of service accounts concerned: {count}', { count: String(serviceAccountCount) })}
            </DialogContentText>
          )}
        </>
      )}
      submitLabel={hasServiceAccounts ? t('Delete anyway') : t('Delete')}
      submitColor={hasServiceAccounts ? 'error' : confirmationColor}
    />
  );
};

export default GroupDeleteDialog;
