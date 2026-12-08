import { Button, IconButton } from '@filigran/design-system';
import { MoreVert } from '@mui/icons-material';
import { Dialog, DialogActions, DialogContent, DialogContentText, Menu, MenuItem } from '@mui/material';
import { useMemo, useState } from 'react';
import { useDispatch } from 'react-redux';

import {
  deleteInjectorContract,
  directFetchInjectorContract,
  updateInjectorContract,
  updateInjectorContractMapping,
} from '../../../../../actions/InjectorContracts.ts';
import Drawer from '../../../../../components/common/Drawer';
import Transition from '../../../../../components/common/Transition';
import { useFormatter } from '../../../../../components/i18n';
import Loader from '../../../../../components/Loader';
import { executionThresholdFieldValue, parseExecutionThresholdMinutes } from '../../../../../utils/executionThreshold';
import { attackPatternOptions } from '../../../../../utils/Option';
import { Can } from '../../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../../utils/permissions/types';
import InjectorContractCustomForm from './InjectorContractCustomForm';
import InjectorContractForm from './InjectorContractForm';

const InjectorContractPopover = ({
  injectorContract,
  onUpdate,
  onDelete,
  attackPatternsMap,
  killChainPhasesMap,
  domains,
}) => {
  const [openDelete, setOpenDelete] = useState(false);
  const [openEdit, setOpenEdit] = useState(false);
  // The contracts search row has no execution threshold: the custom form loads the contract by id first,
  // so that Update shows the stored default and does not save it back as empty. undefined = not loaded.
  const [storedThreshold, setStoredThreshold] = useState(undefined);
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
    if (injectorContract.injector_contract_custom) {
      setStoredThreshold(undefined);
      directFetchInjectorContract(injectorContract.injector_contract_id)
        .then(result => setStoredThreshold(
          executionThresholdFieldValue(result.data?.injector_contract_execution_threshold_minutes),
        ))
        .catch(() => setOpenEdit(false)); // never open a form that would save the default as empty
    }
  };
  const handleCloseEdit = () => setOpenEdit(false);

  const onSubmitInjectorContractEdit = (data) => {
    const inputValues = {
      contract_attack_patterns_ids: data.injector_contract_attack_patterns,
      contract_domains: data.injector_contract_domains,
      contract_tags_ids: data.injector_contract_tags,
    };

    return dispatch(
      updateInjectorContractMapping(
        injectorContract.injector_contract_id,
        inputValues,
      ),
    ).then((result) => {
      if (result.entities && onUpdate) {
        onUpdate(result.entities.injector_contracts[result.result]);
      }
      handleCloseEdit();
    });
  };

  const onSubmitInjectorCustomFormEdit = (data, fields) => {
    const injectorContractContent = JSON.parse(injectorContract.injector_contract_content);
    const newInjectorContractContent = {
      ...injectorContractContent,
      label: { en: data.injector_contract_name },
      fields: injectorContractContent.fields.map((field) => {
        const newField = { ...field };
        if (fields[field.key]?.readOnly != null) {
          newField.readOnly = fields[field.key]?.readOnly;
        }
        if (fields[field.key]?.defaultValue != null) {
          newField.defaultValue = field.cardinality === '1' ? fields[field.key]?.defaultValue : [fields[field.key]?.defaultValue];
        }
        return newField;
      }),
    };

    const inputValues = {
      contract_labels: { en: data.injector_contract_name },
      contract_attack_patterns_ids: data.injector_contract_attack_patterns.map(item => item.id),
      contract_content: JSON.stringify(newInjectorContractContent),
      // Empty = no contract default: the platform setting applies.
      contract_execution_threshold_minutes: parseExecutionThresholdMinutes(data.injector_contract_execution_threshold_minutes),
      contract_domains: data.injector_contract_domains.map((d) => {
        return {
          domain_id: d.domain_id,
          domain_name: d.domain_name,
          domain_color: d.domain_color,
        };
      }),
    };

    return dispatch(updateInjectorContract(injectorContract.injector_contract_id, inputValues))
      .then((result) => {
        if (result.entities && onUpdate) {
          onUpdate(result.entities.injector_contracts[result.result]);
        }
        handleCloseEdit();
      });
  };
  const handleOpenDelete = () => {
    setOpenDelete(true);
    handlePopoverClose();
  };
  const handleCloseDelete = () => setOpenDelete(false);
  const submitDelete = () => {
    dispatch(deleteInjectorContract(injectorContract.injector_contract_id)).then(() => {
      if (onDelete) {
        onDelete(injectorContract.injector_contract_id);
      }
    }).catch(() => {}); // the error toast is already shown by delReferential
    handleCloseDelete();
  };

  const initialValues = useMemo(() => ({
    injector_contract_attack_patterns: injectorContract.injector_contract_attack_patterns,
    injector_contract_domains: injectorContract.injector_contract_domains,
    injector_contract_tags: injectorContract.injector_contract_tags ?? [],
    ...(injectorContract.injector_contract_custom
      ? {
          ...injectorContract,
          injector_contract_name: injectorContract.injector_contract_labels.en,
          injector_contract_execution_threshold_minutes: storedThreshold ?? '',
          // The custom form fields hold attack pattern options and domain objects, while the contracts search
          // returns ids (and an updated contract returns domain objects). An id not resolved yet stays an option,
          // so that saving before the attack patterns are loaded does not drop it.
          injector_contract_attack_patterns: (injectorContract.injector_contract_attack_patterns ?? [])
            .map(id => attackPatternOptions([id], attackPatternsMap, killChainPhasesMap)[0] ?? {
              id,
              label: id,
            }),
          injector_contract_domains: domains.filter(d => injectorContract.injector_contract_domains.some(v => (v.domain_id ?? v) === d.domain_id)),
        }
      : {}),
  }), [injectorContract, attackPatternsMap, killChainPhasesMap, domains, storedThreshold]);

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
        <MenuItem
          onClick={handleOpenDelete}
          disabled={!injectorContract.injector_contract_custom}
        >
          {t('Delete')}
        </MenuItem>
      </Menu>
      <Dialog
        open={openDelete}
        onClose={handleCloseDelete}
        slots={{ transition: Transition }}
        slotProps={{ paper: { elevation: 1 } }}
      >
        <DialogContent>
          <DialogContentText>
            {t('Do you want to delete this inject contract?')}
          </DialogContentText>
        </DialogContent>
        <DialogActions>
          <Button type="button" priority="secondary" onClick={handleCloseDelete}>{t('Cancel')}</Button>
          <Button type="button" variant="destructive" onClick={submitDelete}>
            {t('Delete')}
          </Button>
        </DialogActions>
      </Dialog>
      {/* Drawer takes ONE child, here its render function: a list of conditional siblings crashes it. */}
      <Drawer
        open={openEdit}
        handleClose={handleCloseEdit}
        title={t('Update the injector contract')}
      >
        {() => {
          if (!injectorContract.injector_contract_custom) {
            return (
              <InjectorContractForm
                initialValues={initialValues}
                editing
                onSubmit={onSubmitInjectorContractEdit}
                handleClose={handleCloseEdit}
              />
            );
          }
          if (storedThreshold === undefined) {
            return <Loader variant="inElement" />;
          }
          return (
            <InjectorContractCustomForm
              initialValues={initialValues}
              editing
              onSubmit={onSubmitInjectorCustomFormEdit}
              handleClose={handleCloseEdit}
              contractTemplate={injectorContract}
            />
          );
        }}
      </Drawer>
    </>
  );
};

export default InjectorContractPopover;
