import { Slider } from '@filigran/design-system';
import { type ReactNode, useEffect, useId } from 'react';
import { useController, useFormContext } from 'react-hook-form';

interface Props {
  name: string;
  /** Visible label. Without it, `ariaLabel` is the accessible name of the thumb. */
  label?: string;
  ariaLabel?: string;
  helperText?: ReactNode;
  min?: number;
  max?: number;
  step?: number;
  disabled?: boolean;
  /** Draws `min` and `max` under the track. */
  showBounds?: boolean;
}

/**
 * Single-thumb slider bound to a number in the form. The library slider takes and
 * returns an array (one entry per thumb): the form keeps the plain number.
 *
 * A slider always shows a value, so a form value that is not a finite number (unset, null, a
 * string) becomes `min` as the field's default value: the form submits what the thumb shows,
 * and the form is not marked dirty.
 */
const SliderFieldController = ({
  name,
  label,
  ariaLabel,
  helperText,
  min = 0,
  max = 100,
  step = 1,
  disabled = false,
  showBounds = false,
}: Props) => {
  const { control, resetField } = useFormContext();
  const { field, fieldState: { error } } = useController({
    name,
    control,
  });
  const errorId = useId();
  const hasNumber = Number.isFinite(field.value);

  useEffect(() => {
    if (!hasNumber) {
      resetField(name, { defaultValue: min });
    }
  }, [hasNumber, name, min, resetField]);

  return (
    // The library slider has no error state (Slider usage contract, RULE-04): the field around
    // it carries the message, read by screen readers through the thumb's aria-describedby.
    <div style={{
      display: 'flex',
      flexDirection: 'column',
      gap: 8,
      width: '100%',
    }}
    >
      <Slider
        ref={field.ref}
        name={field.name}
        label={label}
        aria-label={label ? undefined : ariaLabel}
        aria-describedby={error?.message ? errorId : undefined}
        helperText={helperText}
        min={min}
        max={max}
        step={step}
        disabled={disabled}
        showBounds={showBounds}
        value={[hasNumber ? field.value : min]}
        onValueChange={([value]) => field.onChange(value)}
        // Leaving the thumb marks the field touched even when it did not move; so does the end of a drag.
        onBlur={field.onBlur}
        onValueCommit={field.onBlur}
      />
      {error?.message && (
        // Same text style as the error message of the library Input.
        <span id={errorId} className="font-sans-plex font-normal text-1 text-input-error">
          {error.message}
        </span>
      )}
    </div>
  );
};

export default SliderFieldController;
