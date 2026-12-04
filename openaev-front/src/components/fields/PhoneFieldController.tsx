import {
  Combobox,
  ComboboxContent,
  ComboboxControls,
  ComboboxField,
  ComboboxInput,
  ComboboxLabel,
  ComboboxTrigger,
} from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent, useEffect, useRef, useState } from 'react';
import { useController, useFormContext, useWatch } from 'react-hook-form';

import { type DialCodeOption, dialCodeOption, dialCodeOptions, splitPhoneNumber } from '../../utils/Option';
import { useFormatter } from '../i18n';
import TextFieldFds from './TextFieldFds';

interface Props {
  name: string;
  label: string;
  required?: boolean;
  disabled?: boolean;
  /** Name of the country field used to prefill the dial code. */
  countryFieldName?: string;
}

const options = [...dialCodeOptions()];

// Search by country name or dial code, the trigger only shows the dial code.
const filterOptions = (list: DialCodeOption[], inputValue: string) => {
  const query = inputValue.trim().toLowerCase();
  return query
    ? list.filter(option => `${option.label} ${option.dialCode}`.toLowerCase().includes(query))
    : list;
};

const PhoneFieldController: FunctionComponent<Props> = ({
  name,
  label,
  required = false,
  disabled = false,
  countryFieldName,
}) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const dialCodeLabel = t('Dial code');
  const { control } = useFormContext();
  const {
    field,
    fieldState: { error },
  } = useController({
    name,
    control,
  });
  const selectedCountryCode = useWatch({
    control,
    name: countryFieldName ?? '',
    disabled: !countryFieldName,
  }) as string | undefined;

  const value: string = field.value ?? '';
  const [countryCode, setCountryCode] = useState<string>(() => splitPhoneNumber(value, selectedCountryCode).country?.id ?? '');
  const valueRef = useRef(value);
  valueRef.current = value;

  // Keep the dial code in sync when the value is set from outside (form reset, initial values).
  // Dial codes are not unique (+1 is shared): the user's country breaks the tie, and the dial
  // code is only resynced when the prefix really differs.
  useEffect(() => {
    const detected = splitPhoneNumber(value, selectedCountryCode).country;
    if (detected && detected.dialCode !== dialCodeOption(countryCode)?.dialCode) {
      setCountryCode(detected.id);
    }
  }, [value]);

  // Prefill the dial code from the selected country.
  // Without a number only the local state changes, so nothing is persisted.
  // With a number the prefix is rewritten only when it is the dial code of the previous country,
  // so a country change followed by a revert restores the number. Initial load, a reset bringing
  // its own number, and a prefix picked by hand are left untouched.
  const previousCountryCodeRef = useRef(selectedCountryCode);
  useEffect(() => {
    const previousOption = dialCodeOption(previousCountryCodeRef.current);
    previousCountryCodeRef.current = selectedCountryCode;
    const option = dialCodeOption(selectedCountryCode);
    if (!option) {
      return;
    }
    const { country: currentCountry, nationalNumber: currentNationalNumber } = splitPhoneNumber(valueRef.current, previousOption?.id);
    if (!currentNationalNumber) {
      setCountryCode(option.id);
      return;
    }
    if (!previousOption || currentCountry?.dialCode !== previousOption.dialCode) {
      return;
    }
    setCountryCode(option.id);
    const nextValue = `${option.dialCode}${currentNationalNumber}`;
    if (nextValue !== valueRef.current) {
      field.onChange(nextValue);
    }
  }, [selectedCountryCode]);

  const selectedCountry = dialCodeOption(countryCode) ?? null;
  const dialCode = selectedCountry?.dialCode ?? '';
  const nationalNumber = value.startsWith(dialCode) ? value.slice(dialCode.length) : value;

  const handleCountryChange = (option: DialCodeOption | null) => {
    setCountryCode(option?.id ?? '');
    field.onChange(nationalNumber ? `${option?.dialCode ?? ''}${nationalNumber}` : '');
  };

  const handleNumberChange = (nextNationalNumber: string) => {
    field.onChange(nextNationalNumber ? `${dialCode}${nextNationalNumber}` : '');
  };

  return (
    <div style={{
      display: 'flex',
      gap: theme.spacing(1),
      alignItems: 'flex-start',
    }}
    >
      <div style={{ width: 120 }}>
        <Combobox<DialCodeOption>
          options={options}
          value={selectedCountry}
          onValueChange={option => handleCountryChange(option as DialCodeOption | null)}
          getOptionLabel={option => option.dialCode}
          isOptionEqualToValue={(option, selected) => option.id === selected.id}
          filterOptions={filterOptions}
          disabled={disabled}
          error={!!error}
          renderOption={option => (
            <span style={{ whiteSpace: 'nowrap' }}>{`${option.label} (${option.dialCode})`}</span>
          )}
        >
          {/* One line in every language, so the input stays aligned with the number field next to it. */}
          <ComboboxLabel
            title={dialCodeLabel}
            style={{
              display: 'block',
              whiteSpace: 'nowrap',
              overflow: 'hidden',
              textOverflow: 'ellipsis',
            }}
          >
            {dialCodeLabel}
          </ComboboxLabel>
          <ComboboxField>
            <ComboboxInput />
            <ComboboxControls>
              <ComboboxTrigger />
            </ComboboxControls>
          </ComboboxField>
          <ComboboxContent style={{ minWidth: 260 }} />
        </Combobox>
      </div>
      <TextFieldFds
        ref={field.ref}
        name={field.name}
        label={label}
        required={required}
        disabled={disabled}
        value={nationalNumber}
        onChange={event => handleNumberChange(event.target.value)}
        onBlur={field.onBlur}
        error={error?.message}
        style={{ flexGrow: 1 }}
      />
    </div>
  );
};

export default PhoneFieldController;
