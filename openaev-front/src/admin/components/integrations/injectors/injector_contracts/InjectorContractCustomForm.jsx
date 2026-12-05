import { Button, Switch } from '@filigran/design-system';
import { RichTextEditor } from '@filigran/rich-text-editor';
import { Grid, Typography } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import * as PropTypes from 'prop-types';
import { useState } from 'react';
import { Field, Form } from 'react-final-form';

import DomainsAutocompleteField from '../../../../../components/DomainsAutocompleteField.tsx';
import OldTextField from '../../../../../components/fields/OldTextField';
import TextFieldFds from '../../../../../components/fields/TextFieldFds';
import { useFormatter } from '../../../../../components/i18n';
import OldAttackPatternField from '../../../../../components/OldAttackPatternField';
import { useHelper } from '../../../../../store';
import { EXECUTION_THRESHOLD_MAX, EXECUTION_THRESHOLD_MIN, isValidExecutionThresholdMinutes } from '../../../../../utils/executionThreshold';

const InjectorContractForm = (props) => {
  const { onSubmit, initialValues, editing, handleClose, contractTemplate } = props;
  const [fields, setFields] = useState({});
  const theme = useTheme();
  const { t } = useFormatter();
  const validate = (values) => {
    const errors = {};

    if (!values.injector_contract_name) {
      errors.injector_contract_name = t('This field is required.');
    }

    if (!Array.isArray(values.injector_contract_domains) || values.injector_contract_domains.length === 0) {
      errors.injector_contract_domains = t('This field is required.');
    }

    if (!isValidExecutionThresholdMinutes(values.injector_contract_execution_threshold_minutes)) {
      errors.injector_contract_execution_threshold_minutes = t('The value must be between 1 and 1440');
    }

    return errors;
  };

  const contract = JSON.parse(contractTemplate.injector_contract_content);
  const domainOptions = useHelper((helper) => {
    return helper.getDomains();
  });

  const renderField = (field) => {
    switch (field.type) {
      case 'textarea':
        return field.richText
          ? (
              <RichTextEditor
                variant="outlined"
                data={fields[field.key]?.defaultValue ?? field.defaultValue ?? ''}
                onChange={(_, editor) => {
                  setFields({
                    ...fields,
                    [field.key]: { defaultValue: editor.getData() },
                  });
                }}
              />
            )
          : (
              <TextFieldFds
                multiline={true}
                rows={10}
                style={{ marginTop: 5 }}
                value={fields[field.key]?.defaultValue ?? field.defaultValue}
                onChange={event => setFields({
                  ...fields,
                  [field.key]: { defaultValue: event.target.value },
                })}
              />
            );
      case 'number':
        return (
          <TextFieldFds
            type="number"
            style={{ marginTop: 5 }}
            value={fields[field.key]?.defaultValue ?? field.defaultValue}
            onChange={event => setFields({
              ...fields,
              [field.key]: { defaultValue: event.target.value },
            })}
          />
        );
      default:
        return (
          <TextFieldFds
            style={{ marginTop: 5 }}
            value={fields[field.key]?.defaultValue ?? field.defaultValue}
            onChange={event => setFields({
              ...fields,
              [field.key]: { defaultValue: event.target.value },
            })}
          />
        );
    }
  };
  return (
    <Form
      keepDirtyOnReinitialize={true}
      initialValues={initialValues}
      onSubmit={data => onSubmit(data, fields)}
      validate={validate}
      mutators={{
        setValue: ([field, value], state, { changeValue }) => {
          changeValue(state, field, () => value);
        },
      }}
    >
      {({ handleSubmit, form, values, submitting }) => (
        <form id="injectorContractCustomForm" onSubmit={handleSubmit}>
          <OldTextField
            name="injector_contract_name"
            label={t('Name')}
          />
          <OldAttackPatternField
            name="injector_contract_attack_patterns"
            label={t('Attack patterns')}
            values={values}
            setFieldValue={form.mutators.setValue}
            style={{ marginTop: theme.spacing(3) }}
            useExternalId={!editing}
          />
          <Field name="injector_contract_domains">
            {({ input, meta }) => (
              <DomainsAutocompleteField
                input={input}
                meta={meta}
                domainOptions={domainOptions}
                label={t('Domains')}
              />
            )}
          </Field>
          <OldTextField
            name="injector_contract_execution_threshold_minutes"
            label={t('Default execution threshold (minutes)')}
            type="number"
            min={EXECUTION_THRESHOLD_MIN}
            max={EXECUTION_THRESHOLD_MAX}
            step={1}
            placeholder={t('Default')}
            helperText={t('Time the injects of this contract wait for their result before they end in error, from 1 to 1440 minutes. An inject can override it. Leave empty to use the platform setting.')}
            style={{ marginTop: theme.spacing(2) }}
          />

          {contract.fields.map((field) => {
            return (
              <div
                key={field.key}
                style={{
                  border: `1px solid ${theme.palette.action.hover}`,
                  padding: 10,
                  borderRadius: 4,
                  marginTop: theme.spacing(2),
                }}
              >
                <Typography variant="h5" gutterBottom={true}>
                  {field.label}
                </Typography>

                <Grid container={true} spacing={3}>
                  <Grid size={6}>
                    <Typography
                      variant="h4"
                      gutterBottom={true}
                      style={{ marginTop: theme.spacing(2) }}
                    >
                      {t('Type')}
                    </Typography>
                    {field.type}
                  </Grid>

                  <Grid size={6}>
                    <Typography
                      variant="h4"
                      gutterBottom={true}
                      style={{ marginTop: theme.spacing(2) }}
                    >
                      {t('Read only')}
                    </Typography>

                    <Switch
                      checked={fields[field.key]?.readOnly ?? field.readOnly}
                      onCheckedChange={checked => setFields({
                        ...fields,
                        [field.key]: { readOnly: checked === true },
                      })}
                      aria-label={`${field.label}: ${t('Read only')}`}
                    />
                  </Grid>
                </Grid>

                <Typography
                  variant="h4"
                  gutterBottom={true}
                  style={{ marginTop: theme.spacing(2) }}
                >
                  {t('Default value')}
                </Typography>

                {renderField(field)}
              </div>
            );
          })}

          <div
            style={{
              float: 'right',
              marginTop: theme.spacing(2),
            }}
          >
            <Button type="button" priority="secondary" onClick={handleClose} disabled={submitting} style={{ marginRight: theme.spacing(2) }}>
              {t('Cancel')}
            </Button>

            <Button type="submit" disabled={submitting}>
              {editing ? t('Update') : t('Create')}
            </Button>
          </div>
        </form>
      )}
    </Form>
  );
};

InjectorContractForm.propTypes = {
  onSubmit: PropTypes.func.isRequired,
  handleClose: PropTypes.func,
  editing: PropTypes.bool,
};

export default InjectorContractForm;
