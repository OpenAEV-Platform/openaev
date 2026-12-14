import { Button, Combobox, ComboboxChips, ComboboxClear, ComboboxContent, ComboboxControls, ComboboxField, ComboboxInput, ComboboxLabel, ComboboxTrigger, Select, SelectContent, SelectItem, SelectLabel, SelectTrigger, SelectValue } from '@filigran/design-system';
import { Alert, Typography } from '@mui/material';
import { type FunctionComponent, type SyntheticEvent, useEffect, useState } from 'react';
import { Controller, type SubmitHandler, useForm } from 'react-hook-form';
import { makeStyles } from 'tss-react/mui';

import { type LoggedHelper } from '../../../../../actions/helper';
import TextFieldFds from '../../../../../components/fields/TextFieldFds';
import { useFormatter } from '../../../../../components/i18n';
import ItemSecurityPlatformType from '../../../../../components/ItemSecurityPlatformType';
import ScaleBar from '../../../../../components/scalebar/ScaleBar';
import { useHelper } from '../../../../../store';
import { type PlatformSettings } from '../../../../../utils/api-types';
import { splitDuration } from '../../../../../utils/Time';
import { type ExpectationInput, type ExpectationInputForm, SECURITY_PLATFORM_TYPES } from './Expectation';
import { formProps, infoMessage } from './ExpectationFormUtils';
import { hasSeveralDefinitions, isManualExpectation, isTechnicalExpectation } from './ExpectationUtils';
import ExpectationGroupField from './field/ExpectationGroupField';
import ExpectationTeamsField from './field/ExpectationTeamsField';
import useExpectationExpirationTime from './useExpectationExpirationTime';

const useStyles = makeStyles()(theme => ({
  marginTop_2: { marginTop: theme.spacing(2) },
  buttons: {
    display: 'flex',
    placeContent: 'end',
    gap: theme.spacing(2),
    marginTop: theme.spacing(2),
  },
  duration: {
    marginTop: 20,
    width: '100%',
    display: 'flex',
    justifyContent: 'space-between',
    border: `1px solid ${theme.palette.primary.main}`,
    borderRadius: 4,
    padding: 15,
  },
  trigger: {
    fontFamily: 'Consolas, monaco, monospace',
    fontSize: 12,
    paddingTop: 15,
    color: theme.palette.primary.main,
  },
}));

interface Props {
  availableExpectations: ExpectationInput[];
  // Names of the phishing steps of the inject: they share one team selection.
  phishingStepNames?: string[];
  // The whole contract list: tells whether it declares a type several times, even when one of them is left to add.
  contractExpectations: ExpectationInput[];
  onSubmit: SubmitHandler<ExpectationInputForm>;
  handleClose: () => void;
}

const ExpectationFormCreate: FunctionComponent<Props> = ({
  availableExpectations = [],
  phishingStepNames = [],
  contractExpectations,
  onSubmit,
  handleClose,
}) => {
  const { t } = useFormatter();
  const { classes } = useStyles();

  const { settings }: { settings: PlatformSettings } = useHelper((helper: LoggedHelper) => ({ settings: helper.getPlatformSettings() }));
  // A choice is kept by its type and name (as isSameDefinition), not its position: the list shrinks as soon as
  // the chosen definition is added, while the dialog is still closing.
  const choiceKey = (choice: ExpectationInput) => `${choice.expectation_type}-${choice.expectation_name}`;
  // One choice per type, pre-filled from its definition, or one per definition (type and name) when the contract
  // declares several of a type (e.g. the phishing steps), so the exact one is re-added.
  const isSameChoice = (a: ExpectationInput, b: ExpectationInput) => (hasSeveralDefinitions(contractExpectations, a.expectation_type)
    ? choiceKey(a) === choiceKey(b)
    : a.expectation_type === b.expectation_type);
  const choices = availableExpectations.filter((e, idx) => availableExpectations.findIndex(other => isSameChoice(other, e)) === idx);
  const choiceLabel = (choice: ExpectationInput) => (hasSeveralDefinitions(contractExpectations, choice.expectation_type)
    ? `${t(choice.expectation_type)} - ${choice.expectation_name}`
    : t(choice.expectation_type));
  const initialType = choices[0]?.expectation_type ?? 'MANUAL';
  const [selectedKey, setSelectedKey] = useState(choices[0] ? choiceKey(choices[0]) : '');
  const selectedChoice = choices.find(choice => choiceKey(choice) === selectedKey);

  const expectationExpirationTime = useExpectationExpirationTime(initialType);

  const getExpectationDefaultScoreByType = (expectationType: string): number => {
    if (expectationType === 'MANUAL') {
      return settings.expectation_manual_default_score_value;
    } else {
      return 100;
    }
  };

  const computeValues = (expectationDefinition?: ExpectationInput): ExpectationInputForm => {
    if (expectationDefinition) {
      const expirationTime = splitDuration(expectationDefinition.expectation_expiration_time || 0);
      return {
        expectation_type: expectationDefinition.expectation_type ?? '',
        expectation_name: expectationDefinition.expectation_name ?? '',
        expectation_description: expectationDefinition.expectation_description ?? '',
        expectation_score: expectationDefinition.expectation_score > 0
          ? expectationDefinition.expectation_score
          : getExpectationDefaultScoreByType(expectationDefinition.expectation_type),
        expectation_expectation_group: expectationDefinition.expectation_expectation_group ?? false,
        expectation_expected_security_platform_types:
          expectationDefinition.expectation_expected_security_platform_types ?? [],
        expectation_team_ids: expectationDefinition.expectation_team_ids ?? [],
        expiration_time_days: Number.parseInt(expirationTime.days, 10),
        expiration_time_hours: Number.parseInt(expirationTime.hours, 10),
        expiration_time_minutes: Number.parseInt(expirationTime.minutes, 10),
        expectation_is_predefined: expectationDefinition.expectation_is_predefined,
      };
    }
    const expirationTime = splitDuration(expectationExpirationTime || 0);
    return {
      expectation_type: initialType,
      expectation_name: '',
      expectation_description: '',
      expectation_score: getExpectationDefaultScoreByType(initialType),
      expectation_expectation_group: false,
      expectation_expected_security_platform_types: [],
      expectation_team_ids: [],
      expiration_time_days: Number.parseInt(expirationTime.days, 10),
      expiration_time_hours: Number.parseInt(expirationTime.hours, 10),
      expiration_time_minutes: Number.parseInt(expirationTime.minutes, 10),
      expectation_is_predefined: false,
    };
  };

  const initialValues: ExpectationInputForm = computeValues(choices[0]);

  const {
    control,
    register,
    handleSubmit,
    formState: { errors, isSubmitting, isValid },
    watch,
    reset,
    setValue,
    getValues,
  } = useForm<ExpectationInputForm>(formProps(initialValues, t));
  const watchType = watch('expectation_type');

  const handleSubmitWithoutPropagation = (e: SyntheticEvent) => {
    e.preventDefault();
    e.stopPropagation();
    handleSubmit(onSubmit)(e);
  };

  useEffect(() => {
    // Once added, the chosen definition leaves the list: keep the submitted values while the dialog closes.
    if (watchType && selectedChoice) {
      reset(computeValues(selectedChoice));
    }
  }, [watchType, selectedKey, reset, availableExpectations]);

  useEffect(() => {
    if (!watchType && initialType) {
      setValue('expectation_type', initialType, { shouldValidate: true });
    }
  }, [watchType, initialType, setValue]);

  return (
    <form noValidate id="expectationForm" onSubmit={handleSubmitWithoutPropagation}>
      <div>
        <Select
          value={selectedKey}
          onValueChange={(next) => {
            // The options are built from choices, so the value is always the key of one of them.
            const nextChoice = choices.find(choice => choiceKey(choice) === next);
            if (nextChoice) {
              setSelectedKey(choiceKey(nextChoice));
              setValue('expectation_type', nextChoice.expectation_type, { shouldValidate: true });
            }
          }}
          error={!!errors.expectation_type}
        >
          <SelectLabel>{t('Type')}</SelectLabel>
          <SelectTrigger className="w-full">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            {choices.map(choice => (<SelectItem key={choiceKey(choice)} value={choiceKey(choice)}>{choiceLabel(choice)}</SelectItem>))}
          </SelectContent>
        </Select>
      </div>
      {(watchType === 'ARTICLE' || watchType === 'CHALLENGE')
        && (
          <Alert
            severity="info"
            className={classes.marginTop_2}
          >
            {infoMessage(getValues().expectation_type, t)}
          </Alert>
        )}
      <TextFieldFds
        required
        label={t('Name')}
        className={classes.marginTop_2}
        error={!!errors.expectation_name}
        helperText={errors.expectation_name?.message}
        {...{ ...register('expectation_name') }}
      />
      <TextFieldFds
        label={t('Description')}
        className={classes.marginTop_2}
        multiline
        error={!!errors.expectation_description}
        helperText={errors.expectation_description?.message}
        {...{ ...register('expectation_description') }}
      />
      {(watchType !== 'VULNERABILITY') && (
        <div className={classes.duration}>
          <div className={classes.trigger}>
            {t('Expiration time')}
          </div>
          <TextFieldFds
            fullWidth={false}
            type="number"
            label={t('Days')}
            style={{ width: '20%' }}
            {...{ ...register('expiration_time_days', { valueAsNumber: true }) }}
          />
          <TextFieldFds
            fullWidth={false}
            {...{ ...register('expiration_time_hours', { valueAsNumber: true }) }}
            type="number"
            label={t('Hours')}
            style={{ width: '20%' }}
          />
          <TextFieldFds
            fullWidth={false}
            {...{ ...register('expiration_time_minutes', { valueAsNumber: true }) }}
            type="number"
            label={t('Minutes')}
            style={{ width: '20%' }}
          />
        </div>
      )}

      <div style={{ marginTop: 20 }}>
        <Typography variant="h4">{t('Scores')}</Typography>
        <ScaleBar expectationType={watchType} expectationExpectedScore={watch('expectation_score')} />
      </div>
      <TextFieldFds
        label={t('Success score')}
        type="number"
        className={classes.marginTop_2}
        error={!!errors.expectation_score}
        helperText={
          errors.expectation_score?.message
        }
        {...{
          ...register('expectation_score', { valueAsNumber: true }),
          min: 0,
          max: 100,
        }}
      />
      {isTechnicalExpectation(watchType) && (
        <div className={classes.marginTop_2}>
          <Controller
            name="expectation_expected_security_platform_types"
            control={control}
            render={({ field }) => (
              <Combobox<string>
                multiple
                options={SECURITY_PLATFORM_TYPES}
                value={field.value ?? []}
                onValueChange={next => field.onChange(next as string[])}
                getOptionLabel={type => type}
                isOptionEqualToValue={(a, b) => a === b}
                renderOption={type => <ItemSecurityPlatformType type={type} />}
                clearable={false}
              >
                <ComboboxLabel>{t('Expected security platforms')}</ComboboxLabel>
                <ComboboxField>
                  <ComboboxChips />
                  {/* An empty selection used to read "Any security platform" in
                      the trigger; with chips the same sentence is the input's
                      placeholder, so it shows exactly when nothing is chosen. */}
                  <ComboboxInput
                    name={field.name}
                    placeholder={t('Any security platform')}
                  />
                  <ComboboxControls>
                    <ComboboxClear />
                    <ComboboxTrigger />
                  </ComboboxControls>
                </ComboboxField>
                <ComboboxContent />
              </Combobox>
            )}
          />
        </div>
      )}
      {isManualExpectation(watchType) && (
        <ExpectationTeamsField
          control={control}
          currentName={watch('expectation_name')}
          phishingStepNames={phishingStepNames}
        />
      )}
      {(watchType !== 'VULNERABILITY') && (
        <ExpectationGroupField isTechnicalExpectation={isTechnicalExpectation(watchType)} control={control} />
      )}
      <div className={classes.buttons}>
        <Button type="button" priority="secondary" onClick={handleClose} disabled={isSubmitting}>
          {t('Cancel')}
        </Button>
        <Button type="submit" disabled={!isValid || isSubmitting}>
          {t('Create')}
        </Button>
      </div>
    </form>
  );
};

export default ExpectationFormCreate;
