import { Alert, Button, Chip, IconButton, Text } from '@filigran/design-system';
import { Add, DeleteOutlined } from '@mui/icons-material';
import { useTheme } from '@mui/material/styles';
import { CheckIndeterminateIcon } from 'filigran-icon';
import { useState } from 'react';
import { useFieldArray, useFormContext, useWatch } from 'react-hook-form';

import { deleteThreatArsenalActionRemediation } from '../../../../actions/threat_arsenals/threatArsenal-actions';
import DialogDelete from '../../../../components/common/DialogDelete';
import SelectFieldController from '../../../../components/fields/SelectFieldController';
import TextFieldController from '../../../../components/fields/TextFieldController';
import { useFormatter } from '../../../../components/i18n';
import { type ThreatArsenalRemediationInput, type ThreatArsenalRemediationOutput } from '../../../../utils/api-types';
import { criticalityItems } from '../../assets/asset-categories';
import InjectFormSection from '../../common/injects/form/InjectFormSection';
import RemediationAuthorChip from '../../remediations/RemediationAuthorChip';
import RemediationSteps from '../../remediations/RemediationSteps';
import { EMPTY_REMEDIATION } from '../utils/actionFormValues';
import useArgumentRowStyles from './useArgumentRowStyles';

const FIELD = 'action_remediation';
const CONTENT = `${FIELD}.threat_arsenal_remediation_content`;
const PREREQUISITES = `${CONTENT}.guidance_prerequisites`;
const REFERENCES = `${CONTENT}.guidance_references`;

interface Props {
  // Only a saved action can delete its remediation.
  actionId?: string;
  // What the backend holds: who wrote it, and whether there is one to delete.
  savedRemediation?: ThreatArsenalRemediationOutput;
  onDeleted: () => void;
}

const ActionRemediationFormTab = ({ actionId, savedRemediation, onDeleted }: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const { classes } = useArgumentRowStyles();
  const { control, setValue } = useFormContext();
  const [deleteOpen, setDeleteOpen] = useState(false);

  const remediation: ThreatArsenalRemediationInput | undefined = useWatch({
    control,
    name: FIELD,
  });
  const prerequisites: string[] = useWatch({
    control,
    name: PREREQUISITES,
  }) ?? [];
  const { fields: referenceFields, append: appendReference, remove: removeReference } = useFieldArray({
    control,
    name: REFERENCES,
  });

  const addButtonStyle = {
    width: '100%',
    height: theme.spacing(4),
  };
  const column = {
    display: 'flex',
    flexDirection: 'column',
    gap: theme.spacing(2),
  } as const;

  const deleteRemediation = async () => {
    if (!actionId) return;
    await deleteThreatArsenalActionRemediation(actionId);
    setDeleteOpen(false);
    setValue(FIELD, undefined);
    onDeleted();
  };

  const savedSteps = savedRemediation?.threat_arsenal_remediation_content.guidance_steps ?? [];
  const savedNoPatch = savedRemediation?.threat_arsenal_remediation_patch_status === 'NO_PATCH';

  const deleteCell = (label: string, onClick: () => void) => (
    <div className={classes.deleteCell}>
      <span aria-hidden className={classes.deleteLabelSpacer}>&nbsp;</span>
      <div className={classes.deleteControl}>
        <IconButton
          icon={<DeleteOutlined />}
          variant="destructive"
          aria-label={label}
          onClick={onClick}
          priority="tertiary"
          size="sm"
        />
      </div>
    </div>
  );

  if (!remediation) {
    return (
      <div style={column}>
        <Text variant="content-base">{t('No remediation was written for this action yet.')}</Text>
        <Button
          type="button"
          priority="secondary"
          style={{ alignSelf: 'flex-start' }}
          onClick={() => setValue(FIELD, EMPTY_REMEDIATION, { shouldDirty: true })}
        >
          <Add fontSize="small" />
          {t('Add a remediation')}
        </Button>
      </div>
    );
  }

  return (
    <div style={column}>
      {savedRemediation && (
        <div style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: theme.spacing(1),
        }}
        >
          <div style={{
            display: 'flex',
            gap: theme.spacing(1),
          }}
          >
            <RemediationAuthorChip author={savedRemediation.threat_arsenal_remediation_author} />
            <Chip label={savedNoPatch ? t('No patch') : t('Patch')} />
            {savedRemediation.threat_arsenal_remediation_outdated && (
              <Chip startIcon={<CheckIndeterminateIcon fontSize="small" />} label={t('Outdated, needs review')} severity="medium" />
            )}
          </div>
          {actionId && (
            <Button type="button" variant="destructive" priority="secondary" size="sm" onClick={() => setDeleteOpen(true)}>
              <DeleteOutlined fontSize="small" />
              {t('Delete the remediation')}
            </Button>
          )}
        </div>
      )}

      {savedNoPatch && (
        <Alert
          severity="warning"
          title={t('There is no patch or fix for this action.')}
          description={(
            <>
              <div>{savedRemediation?.threat_arsenal_remediation_no_patch_reason}</div>
              <div>{t('Changing this remediation makes it a patch and removes this reason.')}</div>
            </>
          )}
        />
      )}

      <div style={{
        display: 'grid',
        gridTemplateColumns: '2fr 1fr',
        gap: theme.spacing(2),
      }}
      >
        <TextFieldController name={`${FIELD}.threat_arsenal_remediation_title`} label={t('Title')} required />
        <SelectFieldController name={`${FIELD}.threat_arsenal_remediation_base_criticality`} label={t('Criticality')} items={criticalityItems(t)} required />
      </div>
      <TextFieldController name={`${CONTENT}.guidance_summary`} label={t('Summary')} multiline rows={3} />

      {savedSteps.length > 0 && (
        <InjectFormSection title={t('Steps')} helper={t('The steps come from XTM One: they are kept as they are.')}>
          <RemediationSteps steps={savedSteps} />
        </InjectFormSection>
      )}

      <InjectFormSection title={t('Prerequisites')} helper={t('What must be true before applying the remediation.')}>
        {/* Plain strings: useFieldArray only handles objects, so the list is edited by index. */}
        {prerequisites.map((_prerequisite, index) => (
          <div key={index} className={classes.alignedRow} style={{ display: 'flex' }}>
            <TextFieldController name={`${PREREQUISITES}.${index}`} label={t('Prerequisite {number}', { number: String(index + 1) })} required />
            {deleteCell(t('Delete'), () => setValue(PREREQUISITES, prerequisites.filter((_, other) => other !== index), { shouldDirty: true }))}
          </div>
        ))}
        <Button
          type="button"
          priority="secondary"
          style={addButtonStyle}
          onClick={() => setValue(PREREQUISITES, [...prerequisites, ''], { shouldDirty: true })}
        >
          <Add fontSize="small" />
          {t('New prerequisite')}
        </Button>
      </InjectFormSection>

      <InjectFormSection title={t('Impact and rollback')}>
        <TextFieldController name={`${CONTENT}.guidance_impact`} label={t('Impact')} multiline rows={2} />
        <TextFieldController name={`${CONTENT}.guidance_rollback`} label={t('Rollback')} multiline rows={2} />
      </InjectFormSection>

      <InjectFormSection title={t('References')}>
        {referenceFields.map((referenceField, index) => (
          <div key={referenceField.id} className={classes.alignedRow} style={{ display: 'flex' }}>
            <TextFieldController name={`${REFERENCES}.${index}.reference_label`} label={t('Label')} />
            <TextFieldController name={`${REFERENCES}.${index}.reference_url`} label={t('URL')} required />
            {deleteCell(t('Delete'), () => removeReference(index))}
          </div>
        ))}
        <Button
          type="button"
          priority="secondary"
          style={addButtonStyle}
          onClick={() => appendReference({
            reference_label: '',
            reference_url: '',
          })}
        >
          <Add fontSize="small" />
          {t('New reference')}
        </Button>
      </InjectFormSection>

      <DialogDelete
        open={deleteOpen}
        handleClose={() => setDeleteOpen(false)}
        handleSubmit={deleteRemediation}
        text={t('Do you want to delete the remediation of this action?')}
      />
    </div>
  );
};

export default ActionRemediationFormTab;
