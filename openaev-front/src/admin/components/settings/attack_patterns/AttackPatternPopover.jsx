import { Button, IconButton } from '@filigran/design-system';
import { MoreVert } from '@mui/icons-material';
import { Dialog, DialogActions, DialogContent, DialogContentText, Menu, MenuItem } from '@mui/material';
import { useState } from 'react';
import { useDispatch } from 'react-redux';

import { deleteAttackPattern, updateAttackPattern } from '../../../../actions/AttackPattern';
import Drawer from '../../../../components/common/Drawer';
import Transition from '../../../../components/common/Transition';
import { useFormatter } from '../../../../components/i18n';
import { pick } from '../../../../utils/object';
import { killChainPhaseOptions } from '../../../../utils/Option';
import { Can } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import AttackPatternForm from './AttackPatternForm';

const AttackPatternPopover = ({ attackPattern, killChainPhasesMap, onUpdate, onDelete }) => {
  const [openDelete, setOpenDelete] = useState(false);
  const [openEdit, setOpenEdit] = useState(false);
  const [anchorEl, setAnchorEl] = useState(null);
  const dispatch = useDispatch();
  const { t } = useFormatter();
  const handlePopoverOpen = (event) => {
    event.stopPropagation();
    setAnchorEl(event.currentTarget);
  };
  const handlePopoverClose = () => setAnchorEl(null);
  const handleOpenEdit = () => {
    setOpenEdit(true);
    handlePopoverClose();
  };
  const handleCloseEdit = () => setOpenEdit(false);
  const onSubmitEdit = (data) => {
    const inputValues = {
      ...data,
      attack_pattern_kill_chain_phases: data.attack_pattern_kill_chain_phases.map(item => item.id),
    };
    return dispatch(updateAttackPattern(attackPattern.attack_pattern_id, inputValues)).then((result) => {
      if (result.result && onUpdate) {
        const attackPatternUpdated = result.entities.attackpatterns[result.result];
        onUpdate(attackPatternUpdated);
      }
      return (result.result ? handleCloseEdit() : result);
    });
  };

  const handleOpenDelete = () => {
    setOpenDelete(true);
    handlePopoverClose();
  };
  const handleCloseDelete = () => setOpenDelete(false);
  const submitDelete = () => {
    dispatch(deleteAttackPattern(attackPattern.attack_pattern_id)).then(
      () => {
        if (onDelete) {
          onDelete(attackPattern.attack_pattern_id);
        }
      },
    );
    handleCloseDelete();
  };
  const attackPatternKillChainPhases = killChainPhaseOptions(attackPattern.attack_pattern_kill_chain_phases, killChainPhasesMap);
  const initialValues = {
    ...pick(attackPattern, [
      'attack_pattern_external_id',
      'attack_pattern_name',
      'attack_pattern_description',
    ]),
    attack_pattern_kill_chain_phases: attackPatternKillChainPhases,
  };
  return (
    <>
      <Can I={ACTIONS.MANAGE} a={SUBJECTS.TENANT_SETTINGS}>
        <IconButton
          icon={<MoreVert fontSize="small" />}
          aria-label={t('More actions')}
          onClick={handlePopoverOpen}
          aria-haspopup="true"
          priority="tertiary"
          size="sm"
        />
      </Can>
      <Menu
        anchorEl={anchorEl}
        open={Boolean(anchorEl)}
        onClose={handlePopoverClose}
      >
        <MenuItem onClick={handleOpenEdit}>{t('Update')}</MenuItem>
        <MenuItem onClick={handleOpenDelete}>{t('Delete')}</MenuItem>
      </Menu>
      <Dialog
        open={openDelete}
        onClose={handleCloseDelete}
        slots={{ transition: Transition }}
        slotProps={{ paper: { elevation: 1 } }}
      >
        <DialogContent>
          <DialogContentText>
            {t('Do you want to delete this attack pattern?')}
          </DialogContentText>
        </DialogContent>
        <DialogActions>
          <Button type="button" priority="secondary" onClick={handleCloseDelete}>{t('Cancel')}</Button>
          <Button type="button" variant="destructive" onClick={submitDelete}>
            {t('Delete')}
          </Button>
        </DialogActions>
      </Dialog>
      <Drawer
        open={openEdit}
        handleClose={handleCloseEdit}
        title={t('Update the attack pattern')}
      >
        <AttackPatternForm
          initialValues={initialValues}
          editing
          onSubmit={onSubmitEdit}
          handleClose={handleCloseEdit}
        />
      </Drawer>
    </>
  );
};

export default AttackPatternPopover;
