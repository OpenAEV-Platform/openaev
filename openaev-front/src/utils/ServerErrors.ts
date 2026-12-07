import { type FieldPath, type FieldValues, type UseFormSetError } from 'react-hook-form';

import { isReferentialError } from './Action';

/**
 * Shows under their field the messages the API refused a form with.
 *
 * `postReferential` / `putReferential` resolve with an error bag keyed by field name (see
 * `buildError`) instead of rejecting, and the form's `onSubmit` hands that bag back. React Hook
 * Form ignores what `onSubmit` returns, so the bag is read here. Keys that are not a field of
 * the form are ignored: the toast of the error handler already reported them.
 */
export const applyServerFieldErrors = <T extends FieldValues>(
  result: unknown,
  setError: UseFormSetError<T>,
  fields: readonly FieldPath<T>[],
  translate: (message: string) => string,
) => {
  if (!isReferentialError(result)) {
    return;
  }
  const bag = result as Record<string, unknown>;
  fields.forEach((field) => {
    const message = bag[field];
    if (typeof message === 'string' && message) {
      setError(field, {
        type: 'server',
        message: translate(message),
      });
    }
  });
};
