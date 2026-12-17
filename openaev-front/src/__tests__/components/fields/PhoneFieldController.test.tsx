import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { act, cleanup, render } from '@testing-library/react';
import { FormProvider, useForm, type UseFormReturn } from 'react-hook-form';
import { afterEach, describe, expect, it, vi } from 'vitest';

import PhoneFieldController from '../../../components/fields/PhoneFieldController';

vi.mock('../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));

interface Values {
  user_country: string;
  user_phone: string;
}

const renderField = (defaultValues: Values) => {
  const form: { current?: UseFormReturn<Values> } = {};
  const Harness = () => {
    const methods = useForm<Values>({ defaultValues });
    form.current = methods;
    return (
      <FormProvider {...methods}>
        <PhoneFieldController name="user_phone" label="Phone" countryFieldName="user_country" />
      </FormProvider>
    );
  };
  render(
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <Harness />
      </TooltipProvider>
    </ThemeProvider>,
  );
  const selectCountry = (country: string) => act(() => {
    form.current?.setValue('user_country', country, { shouldDirty: true });
  });
  const phone = () => form.current?.getValues('user_phone');
  return {
    selectCountry,
    phone,
  };
};

describe('PhoneFieldController', () => {
  afterEach(cleanup);

  it('given a country changed then reverted should restore the dial code of the number', () => {
    // Arrange
    const { selectCountry, phone } = renderField({
      user_country: 'FRA',
      user_phone: '+33612345678',
    });

    // Act
    selectCountry('DEU');
    const afterChange = phone();
    selectCountry('FRA');

    // Assert
    expect(afterChange).toBe('+49612345678');
    expect(phone()).toBe('+33612345678');
  });

  it('given a saved prefix that is not the dial code of the country should keep it on load', () => {
    // Act
    const { phone } = renderField({
      user_country: 'FRA',
      user_phone: '+1555123456',
    });

    // Assert
    expect(phone()).toBe('+1555123456');
  });
});
