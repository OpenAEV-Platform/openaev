import '@testing-library/jest-dom/vitest';

import { zodResolver } from '@hookform/resolvers/zod';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { FormProvider, useForm } from 'react-hook-form';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { z } from 'zod';

import ColorPickerFieldController from '../../../components/fields/ColorPickerFieldController';
import { FORM_HEX_COLOR_REGEX } from '../../../utils/Colors';

afterEach(cleanup);

const SAVE = 'Save';
const INVALID_COLOR = 'Color must be a valid hex value, e.g. #4CAF50';

interface Values { tag_color: string }

const Harness = ({ onValues, defaultColor = '#4caf50' }: {
  onValues: (values: Values) => void;
  defaultColor?: string;
}) => {
  const methods = useForm<Values>({
    defaultValues: { tag_color: defaultColor },
    resolver: zodResolver(z.object({ tag_color: z.string().regex(FORM_HEX_COLOR_REGEX, { message: INVALID_COLOR }) })),
  });
  return (
    <FormProvider {...methods}>
      <form onSubmit={methods.handleSubmit(onValues)}>
        <ColorPickerFieldController name="tag_color" label="Color" />
        <button type="submit">{SAVE}</button>
      </form>
    </FormProvider>
  );
};

describe('ColorPickerFieldController', () => {
  it('reads the colour from the form context and writes the typed one back', async () => {
    // Arrange
    const onValues = vi.fn();
    render(<Harness onValues={onValues} />);
    const input = screen.getByRole('textbox', { name: 'Color' });
    expect(input).toHaveValue('#4caf50');
    // Act
    fireEvent.change(input, { target: { value: '#112233' } });
    fireEvent.click(screen.getByRole('button', { name: SAVE }));
    // Assert
    await waitFor(() => expect(onValues.mock.calls[0][0]).toEqual({ tag_color: '#112233' }));
  });

  it('blocks the submit and shows the Zod message on a colour that is not #RRGGBB', async () => {
    // Arrange
    const onValues = vi.fn();
    render(<Harness onValues={onValues} defaultColor="red" />);
    // Act
    fireEvent.click(screen.getByRole('button', { name: SAVE }));
    // Assert
    expect(await screen.findByText(INVALID_COLOR)).toBeInTheDocument();
    expect(onValues).not.toHaveBeenCalled();
  });
});
