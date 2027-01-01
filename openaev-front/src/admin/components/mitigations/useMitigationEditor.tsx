import { useState } from 'react';

import DialogDelete from '../../../components/common/DialogDelete';
import { useFormatter } from '../../../components/i18n';
import { type MitigationInput, type MitigationOutput } from '../../../utils/api-types';
import MitigationFormDialog from './MitigationFormDialog';
import { type MitigationEdition } from './MitigationPanel';

interface Props {
  // Writes the mitigation: a new one when `edited` is absent.
  save: (input: MitigationInput, edited?: MitigationOutput) => Promise<unknown>;
  remove: (mitigation: MitigationOutput) => Promise<unknown>;
  isDeletable: (mitigation: MitigationOutput) => boolean;
  onChanged: () => void;
}

// The add, edit and delete dialogs of the mitigations, shared by the Threat Arsenal and the inject result.
const useMitigationEditor = ({ save, remove, isDeletable, onChanged }: Props) => {
  const { t } = useFormatter();
  const [form, setForm] = useState<{
    vendorId: string;
    mitigation?: MitigationOutput;
  }>();
  const [deleting, setDeleting] = useState<MitigationOutput>();

  const edition: MitigationEdition = {
    onAdd: vendorId => setForm({ vendorId }),
    onEdit: mitigation => setForm({
      vendorId: mitigation.mitigation_security_platform ?? '',
      mitigation,
    }),
    onDelete: setDeleting,
    isDeletable,
  };

  const dialogs = (
    <>
      {form && (
        <MitigationFormDialog
          open
          vendorId={form.vendorId}
          mitigation={form.mitigation}
          onClose={() => setForm(undefined)}
          onSubmit={input => save(input, form.mitigation).then(onChanged)}
        />
      )}
      <DialogDelete
        open={!!deleting}
        handleClose={() => setDeleting(undefined)}
        handleSubmit={deleting && (() => remove(deleting).then(() => {
          setDeleting(undefined);
          onChanged();
        }))}
        text={t('Do you want to delete this mitigation?')}
      />
    </>
  );

  return {
    edition,
    dialogs,
  };
};

export default useMitigationEditor;
