import { RichTextField as DsRichTextField } from '@filigran/design-system/rich-text-field';
import { type CSSProperties } from 'react';
import { type Control, Controller, type FieldPath, type FieldValues } from 'react-hook-form';

import TextFieldAskAI from '../../admin/components/common/form/TextFieldAskAI';

interface Props<TFieldValues extends FieldValues = FieldValues> {
  label: string;
  control: Control<TFieldValues>;
  name: FieldPath<TFieldValues>;
  style?: CSSProperties;
  disabled: boolean;
  askAi: boolean;
  inInject: boolean;
  required?: boolean;
}

const RichTextField = <TFieldValues extends FieldValues = FieldValues>({
  control,
  label,
  name,
  style = {},
  disabled,
  askAi,
  inInject,
  required,
}: Props<TFieldValues>) => {
  return (
    <div style={{
      ...style,
      position: 'relative',
    }}
    >
      <Controller
        name={name}
        control={control}
        rules={{ required: true }}
        render={({
          field: { onChange, onBlur, value },
          fieldState: { error: fieldError },
        }) => (
          <>
            <DsRichTextField
              label={label}
              value={value || ''}
              onValueChange={onChange}
              onBlur={onBlur}
              disabled={disabled}
              required={required}
              error={fieldError?.message}
              pageBreak={false}
              taskList={false}
            />
            {askAi && (
              <TextFieldAskAI
                currentValue={value ?? ''}
                setFieldValue={(val) => {
                  onChange(val);
                }}
                format="html"
                variant="ckeditor"
                disabled={disabled}
                inInject={inInject}
              />
            )}
          </>
        )}
      />
    </div>
  );
};

export default RichTextField;
