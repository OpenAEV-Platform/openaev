import { Spinner } from '@filigran/design-system';
import { Alert, DialogContentText } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent } from 'react';

import DialogConfirmation from '../../../components/common/DialogConfirmation';
import { useFormatter } from '../../../components/i18n';
import useLoadedValue from './useLoadedValue';

interface Props {
  open: boolean;
  name: string;
  /** Called on each opening: the accounts may have changed. No deletion is offered until it succeeds. */
  countServiceAccounts: () => Promise<number>;
  /** Confirmation when no service account is concerned. */
  confirmationText: string;
  /** Tone of the delete button of that confirmation. */
  confirmationColor?: 'primary' | 'error';
  onClose: () => void;
  onDelete: () => void | Promise<void>;
}

const ServiceAccountDeleteDialog: FunctionComponent<Props> = ({ open, name, countServiceAccounts, confirmationText, confirmationColor, onClose, onDelete }) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const { value: count, failed } = useLoadedValue(open ? countServiceAccounts : null, [open]);
  const hasServiceAccounts = !!count;
  return (
    <DialogConfirmation
      open={open}
      handleClose={onClose}
      handleSubmit={count === null ? null : onDelete}
      title={hasServiceAccounts ? t('Integrations affected') : undefined}
      text={confirmationText}
      richContent={hasServiceAccounts && (
        <DialogContentText>
          {t('Deleting {name} will stop the integrations that use it. They will no longer be able to connect.', { name: <strong>{name}</strong> })}
        </DialogContentText>
      )}
      extraContent={(
        <>
          {count === null && !failed && (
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
              {t('Service accounts could not be checked, so the deletion is not possible. Close this window and try again.')}
            </Alert>
          )}
          {hasServiceAccounts && (
            <DialogContentText sx={{ mt: 2 }}>
              {t('Number of service accounts concerned: {count}', { count: String(count) })}
            </DialogContentText>
          )}
        </>
      )}
      submitLabel={hasServiceAccounts ? t('Delete anyway') : t('Delete')}
      submitColor={hasServiceAccounts ? 'error' : confirmationColor}
    />
  );
};

export default ServiceAccountDeleteDialog;
