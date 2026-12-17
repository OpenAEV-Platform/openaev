// Execution threshold of an inject or of an injector contract, in minutes (openaev #9415).
// Resolution order on the backend: inject override, then contract default, then the platform setting.

export const EXECUTION_THRESHOLD_MIN = 1;
export const EXECUTION_THRESHOLD_MAX = 1440;

/** The minutes typed in a number field: null when the field is empty (no override), else the number. */
export const parseExecutionThresholdMinutes = (value: string | number | null | undefined): number | null => {
  if (value === null || value === undefined || String(value).trim() === '') {
    return null;
  }
  return Number(value);
};

/** The stored minutes as a form field value: '' when no value is stored (the field shows "Default"). */
export const executionThresholdFieldValue = (minutes: number | null | undefined): number | '' => {
  return minutes === null || minutes === undefined ? '' : minutes;
};

/** True when the field is empty or holds a whole number of minutes from 1 to 1440. */
export const isValidExecutionThresholdMinutes = (value: string | number | null | undefined): boolean => {
  const minutes = parseExecutionThresholdMinutes(value);
  return minutes === null
    || (Number.isInteger(minutes) && minutes >= EXECUTION_THRESHOLD_MIN && minutes <= EXECUTION_THRESHOLD_MAX);
};
