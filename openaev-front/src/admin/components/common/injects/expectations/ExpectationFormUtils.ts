import { zodResolver } from '@hookform/resolvers/zod';
import { type UseFormProps } from 'react-hook-form';
import { z } from 'zod';

import { zodImplement } from '../../../../../utils/Zod';
import { type ExpectationInputForm, ExpectationType } from './Expectation';

export const infoMessage = (type: string, t: (key: string) => string) => {
  if (type === 'ARTICLE') {
    return t('This expectation is handled automatically by the platform and triggered when target reads the articles');
  }
  if (type === 'CHALLENGE') {
    return t('This expectation is handled automatically by the platform and triggered when the target completes the challenges');
  }
  return '';
};

export const formProps = (initialValues: ExpectationInputForm, t: (key: string) => string): UseFormProps<ExpectationInputForm> => ({
  mode: 'onTouched',
  resolver: zodResolver(zodImplement<ExpectationInputForm>().with({
    expectation_type: z.enum(ExpectationType),
    expectation_name: z.string().min(1, { message: t('Should not be empty') }),
    expectation_description: z.string().optional(),
    expectation_score: z.number({ error: t('Score must be a valid number') }).min(1, t('Score must be greater than 0')).max(100, t('Score must be less than or equal to 100')).int(t('Score must be a whole number')),
    expectation_expectation_group: z.boolean(),
    expectation_is_predefined: z.boolean(),
    expectation_expected_security_platform_types: z.array(z.string()).optional(),
    expectation_team_ids: z.array(z.string()).optional(),
    expiration_time_days: z.number().min(0),
    expiration_time_hours: z.number().min(0),
    expiration_time_minutes: z.number().min(0),
  })),
  defaultValues: initialValues,
});
