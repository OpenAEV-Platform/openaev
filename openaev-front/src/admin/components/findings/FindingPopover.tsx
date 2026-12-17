import { type FunctionComponent, useState } from 'react';
import { useNavigate } from 'react-router';

import { deleteFinding } from '../../../actions/findings/finding-actions';
import ButtonPopover, { type VariantButtonPopover } from '../../../components/common/ButtonPopover';
import DialogDelete from '../../../components/common/DialogDelete';
import { useFormatter } from '../../../components/i18n';
import { useAbility } from '../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../utils/permissions/types';

interface Props {
  findingId: string;
  /** `toggle` in a detail header: the 36px kebab that lines up with the header controls. */
  variant?: VariantButtonPopover;
}

/** The actions of a finding: delete, with a confirmation, then back to the Findings page. */
const FindingPopover: FunctionComponent<Props> = ({ findingId, variant = 'toggle' }) => {
  const { t } = useFormatter();
  const navigate = useNavigate();
  const ability = useAbility();

  const [openDelete, setOpenDelete] = useState(false);
  const submitDelete = async () => {
    await deleteFinding(findingId);
    setOpenDelete(false);
    navigate('/admin/findings');
  };

  const entries = [{
    label: 'Delete',
    action: () => setOpenDelete(true),
    userRight: ability.can(ACTIONS.DELETE, SUBJECTS.FINDINGS),
  }];

  return (
    <>
      <ButtonPopover entries={entries} variant={variant} />
      <DialogDelete
        open={openDelete}
        handleClose={() => setOpenDelete(false)}
        handleSubmit={submitDelete}
        text={t('Do you want to delete this finding? Its occurrences are deleted with it; the injects, simulations and assets it was found on are kept.')}
      />
    </>
  );
};

export default FindingPopover;
