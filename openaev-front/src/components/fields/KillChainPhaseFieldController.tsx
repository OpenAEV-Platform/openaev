import {
  Combobox,
  ComboboxChips,
  ComboboxClear,
  ComboboxContent,
  ComboboxControls,
  ComboboxField,
  ComboboxHelperText,
  ComboboxInput,
  ComboboxLabel,
  ComboboxTrigger,
  IconButton,
} from '@filigran/design-system';
import { AddOutlined, RouteOutlined } from '@mui/icons-material';
import { Dialog, DialogContent, DialogTitle } from '@mui/material';
import { type CSSProperties, useState } from 'react';
import { Controller, useFormContext } from 'react-hook-form';

import { type KillChainPhaseHelper } from '../../actions/kill_chain_phases/killchainphase-helper';
import { addKillChainPhase } from '../../actions/KillChainPhase';
import KillChainPhaseForm from '../../admin/components/settings/kill_chain_phases/KillChainPhaseForm';
import { useHelper } from '../../store';
import { type KillChainPhase, type KillChainPhaseCreateInput } from '../../utils/api-types';
import { useAppDispatch } from '../../utils/hooks';
import { Can } from '../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../utils/permissions/types';
import { useFormatter } from '../i18n';

type KillChainPhaseOption = {
  id: string;
  label: string;
};

interface Props {
  name: string;
  label: string;
  style?: CSSProperties;
  required?: boolean;
  disabled?: boolean;
}

const toOption = (phase: KillChainPhase): KillChainPhaseOption => ({
  id: phase.phase_id,
  label: `[${phase.phase_kill_chain_name}] ${phase.phase_name}`,
});

/**
 * Multiple kill chain phase selector for a form shared through `FormProvider`; the value is the
 * list of phase ids. It replaces the final-form `KillChainPhaseField`.
 */
const KillChainPhaseFieldController = ({ name, label, style = {}, required = false, disabled = false }: Props) => {
  const { control } = useFormContext();
  const { t } = useFormatter();
  const dispatch = useAppDispatch();

  const { killChainPhases } = useHelper((helper: KillChainPhaseHelper) => ({ killChainPhases: helper.getKillChainPhases() }));
  const options: KillChainPhaseOption[] = killChainPhases.map(toOption);

  const [creation, setCreation] = useState(false);
  const handleCloseCreation = () => setCreation(false);

  return (
    <Controller
      name={name}
      control={control}
      defaultValue={[]}
      render={({ field: { onChange, value }, fieldState: { error } }) => {
        const ids: string[] = value ?? [];

        const onSubmit = (data: KillChainPhaseCreateInput) => dispatch(addKillChainPhase(data)).then((result: {
          result?: string;
          entities?: { killchainphases: Record<string, KillChainPhase> };
        }) => {
          if (result.result && result.entities) {
            onChange([...ids, result.entities.killchainphases[result.result].phase_id]);
            handleCloseCreation();
            return undefined;
          }
          return result;
        });

        return (
          <div style={{
            position: 'relative',
            ...style,
          }}
          >
            <Combobox<KillChainPhaseOption>
              required={required}
              multiple
              value={options.filter((option: KillChainPhaseOption) => ids.includes(option.id))}
              options={options}
              disabled={disabled}
              selectOnFocus
              keepInputOnBlur
              onValueChange={values => onChange((values as KillChainPhaseOption[]).map(v => v.id))}
              getOptionLabel={option => option.label}
              isOptionEqualToValue={(option, selected) => option.id === selected.id}
              error={!!error}
              renderOption={option => (
                <>
                  <div style={{
                    paddingTop: 4,
                    display: 'inline-block',
                  }}
                  >
                    <RouteOutlined />
                  </div>
                  <div style={{
                    display: 'inline-block',
                    flexGrow: 1,
                    marginLeft: 8,
                  }}
                  >
                    {option.label}
                  </div>
                </>
              )}
            >
              <ComboboxLabel required={required}>{label}</ComboboxLabel>
              <ComboboxField
                adornment={(
                  <Can I={ACTIONS.MANAGE} a={SUBJECTS.TENANT_SETTINGS}>
                    <IconButton
                      size="sm"
                      priority="tertiary"
                      disabled={disabled}
                      onClick={() => setCreation(true)}
                      aria-label={t('Create a new kill chain phase')}
                      icon={<AddOutlined fontSize="small" />}
                    />
                  </Can>
                )}
              >
                <ComboboxChips />
                <ComboboxInput />
                <ComboboxControls>
                  <ComboboxClear />
                  <ComboboxTrigger />
                </ComboboxControls>
              </ComboboxField>
              <ComboboxContent />
              {error?.message ? <ComboboxHelperText>{error.message}</ComboboxHelperText> : null}
            </Combobox>
            <Can I={ACTIONS.MANAGE} a={SUBJECTS.TENANT_SETTINGS}>
              <Dialog
                open={creation}
                onClose={handleCloseCreation}
                slotProps={{ paper: { elevation: 1 } }}
              >
                <DialogTitle>{t('Create a new kill chain phase')}</DialogTitle>
                {/* React bubbles the submit of the nested form through the portal up to the
                    attack pattern form: stop it here. */}
                <DialogContent onSubmit={e => e.stopPropagation()}>
                  <KillChainPhaseForm
                    onSubmit={onSubmit}
                    handleClose={handleCloseCreation}
                  />
                </DialogContent>
              </Dialog>
            </Can>
          </div>
        );
      }}
    />
  );
};

export default KillChainPhaseFieldController;
