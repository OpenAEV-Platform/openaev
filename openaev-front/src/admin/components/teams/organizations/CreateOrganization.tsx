import { type FunctionComponent, useState } from 'react';

import { addOrganization } from '../../../../actions/Organization';
import ButtonCreate from '../../../../components/common/ButtonCreate';
import Drawer from '../../../../components/common/Drawer';
import { useFormatter } from '../../../../components/i18n';
import { type Organization } from '../../../../utils/api-types';
import { useAppDispatch } from '../../../../utils/hooks';
import OrganizationForm, { type OrganizationInputForm } from './OrganizationForm';

interface Props { onCreate?: (result: Organization) => void }

const CreateOrganization: FunctionComponent<Props> = ({ onCreate }) => {
  const dispatch = useAppDispatch();
  const { t } = useFormatter();
  const [open, setOpen] = useState(false);
  const handleClose = () => setOpen(false);

  const onSubmit = async (data: OrganizationInputForm) => {
    const result = await dispatch(addOrganization(data));
    if (result.result) {
      onCreate?.(result.entities.organizations[result.result]);
      handleClose();
    }
    // The error bag flows back to the form, which shows it under the fields it names.
    return result;
  };

  return (
    <div>
      <ButtonCreate onClick={() => setOpen(true)} />
      <Drawer
        open={open}
        handleClose={handleClose}
        title={t('Create an organization')}
      >
        <OrganizationForm
          onSubmit={onSubmit}
          initialValues={{ organization_tags: [] }}
          handleClose={handleClose}
        />
      </Drawer>
    </div>
  );
};

export default CreateOrganization;
