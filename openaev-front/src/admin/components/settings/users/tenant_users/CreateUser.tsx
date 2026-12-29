import { type FunctionComponent } from 'react';

import DialogConfirmation from '../../../../../components/common/DialogConfirmation';
import { useFormatter } from '../../../../../components/i18n';
import { type User } from '../../../../../utils/api-types';
import useAddTenantUser from './hooks/useAddTenantUser';
import UserCreate from './UserCreate';

interface CreateUserProps {
  onCreate?: (user: User) => void;
  disabled?: boolean;
  disabledMessage?: string;
}

const CreateUser: FunctionComponent<CreateUserProps> = ({ onCreate, disabled, disabledMessage }) => {
  const { t } = useFormatter();
  const { submit, confirm, cancel, clearError, errorMessage, confirmationOpen } = useAddTenantUser(onCreate);

  return (
    <>
      <UserCreate
        onSubmit={submit}
        onClose={clearError}
        errorMessage={errorMessage ? t(errorMessage) : null}
        scope="TENANT"
        disabled={disabled}
        disabledMessage={disabledMessage}
      />
      <DialogConfirmation
        open={confirmationOpen}
        handleClose={cancel}
        handleSubmit={confirm}
        text={t('This email already exists on this platform, outside this tenant. Do you want to add this account to this tenant? It keeps its current details: the values you typed are not applied.')}
        submitLabel={t('Add')}
      />
    </>
  );
};

export default CreateUser;
