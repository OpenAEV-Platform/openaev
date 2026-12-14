import { Combobox, ComboboxChips, ComboboxClear, ComboboxContent, ComboboxControls, ComboboxField, ComboboxInput, ComboboxLabel, ComboboxTrigger } from '@filigran/design-system';
import { Alert, FormHelperText } from '@mui/material';
import { type FunctionComponent } from 'react';
import { type Control, Controller } from 'react-hook-form';

import { useFormatter } from '../../../../../../components/i18n';
import { type ExpectationInputForm } from '../Expectation';
import useInjectTeams from './useInjectTeams';

interface Props {
  control: Control<ExpectationInputForm>;
  // Phishing steps share one selection: the form says so and warns about the teams left out.
  phishingStepNames?: string[];
  currentName?: string;
}

const ExpectationTeamsField: FunctionComponent<Props> = ({ control, phishingStepNames = [], currentName }) => {
  const { t } = useFormatter();
  const teams = useInjectTeams();
  const teamsById = new Map(teams.map(team => [team.team_id, team]));
  const otherSteps = currentName && phishingStepNames.includes(currentName)
    ? phishingStepNames.filter(name => name !== currentName)
    : [];

  return (
    <Controller
      name="expectation_team_ids"
      control={control}
      render={({ field }) => {
        const selected = field.value ?? [];
        const notEvaluated = selected.length > 0 && otherSteps.length > 0
          ? teams.filter(team => !selected.includes(team.team_id))
          : [];
        return (
          <div style={{ marginTop: 16 }}>
            <Combobox<string>
              multiple
              options={teams.map(team => team.team_id)}
              value={selected}
              onValueChange={next => field.onChange(next as string[])}
              getOptionLabel={id => teamsById.get(id)?.team_name ?? id}
              isOptionEqualToValue={(a, b) => a === b}
              clearable={false}
            >
              <ComboboxLabel>{t('Teams to evaluate')}</ComboboxLabel>
              <ComboboxField>
                <ComboboxChips />
                <ComboboxInput name={field.name} placeholder={t('All teams of the inject')} />
                <ComboboxControls>
                  <ComboboxClear />
                  <ComboboxTrigger />
                </ComboboxControls>
              </ComboboxField>
              <ComboboxContent />
            </Combobox>
            <FormHelperText>
              {t('Only the selected teams are evaluated on this expectation. All teams still receive the inject')}
            </FormHelperText>
            {otherSteps.length > 0 && (
              <Alert severity="info" sx={{ mt: 1 }}>
                {t('The 3 phishing steps share one team selection. This change also applies to the other steps')}
              </Alert>
            )}
            {notEvaluated.map(team => (
              <Alert severity="warning" sx={{ mt: 1 }} key={team.team_id}>
                {t('{team} still receives the phishing email. A click from this team is tracked, but it is not scored', { team: team.team_name })}
              </Alert>
            ))}
          </div>
        );
      }}
    />
  );
};

export default ExpectationTeamsField;
