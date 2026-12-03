import '@testing-library/jest-dom/vitest';

import { zodResolver } from '@hookform/resolvers/zod';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { FormProvider, useForm } from 'react-hook-form';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { z } from 'zod';

import SliderFieldController from '../../../components/fields/SliderFieldController';
import { expectNoMuiControls } from '../../utils/designSystemAssertions';

afterEach(cleanup);

const SAVE = 'Save';

interface Values { score: number }

const Harness = ({ onValues, defaultScore = 0, disabled = false }: {
  onValues: (values: Values) => void;
  defaultScore?: number;
  disabled?: boolean;
}) => {
  const methods = useForm<Values>({ defaultValues: { score: defaultScore } });
  return (
    <FormProvider {...methods}>
      <form onSubmit={methods.handleSubmit(onValues)}>
        <SliderFieldController name="score" label="Global evaluation" step={10} min={0} max={100} disabled={disabled} />
        <button type="submit">{SAVE}</button>
      </form>
    </FormProvider>
  );
};

describe('SliderFieldController', () => {
  it('shows the form value on a labelled library slider', () => {
    // Arrange
    const { container } = render(<Harness onValues={() => {}} defaultScore={40} />);
    // Act
    const thumb = screen.getByRole('slider', { name: 'Global evaluation' });
    // Assert
    expect(thumb).toHaveAttribute('aria-valuenow', '40');
    expect(thumb).toHaveAttribute('aria-valuemin', '0');
    expect(thumb).toHaveAttribute('aria-valuemax', '100');
    expectNoMuiControls(container, 'the slider field');
  });

  it('submits a plain number, not an array, after a keyboard move', async () => {
    // Arrange
    const onValues = vi.fn();
    render(<Harness onValues={onValues} />);
    const thumb = screen.getByRole('slider', { name: 'Global evaluation' });
    // Act
    fireEvent.keyDown(thumb, { key: 'ArrowRight' });
    fireEvent.click(screen.getByRole('button', { name: SAVE }));
    // Assert
    expect(thumb).toHaveAttribute('aria-valuenow', '10');
    await waitFor(() => expect(onValues.mock.calls[0][0]).toEqual({ score: 10 }));
  });

  it.each([
    ['unset', {}],
    ['null', { score: null }],
  ])('writes the minimum into the form when the value is %s, without making the form dirty', async (_, defaultValues) => {
    // Arrange
    const onValues = vi.fn();
    const Empty = () => {
      const methods = useForm<{ score?: number | null }>({ defaultValues });
      return (
        <FormProvider {...methods}>
          <form onSubmit={methods.handleSubmit(onValues)}>
            <SliderFieldController name="score" ariaLabel="Score" min={5} max={50} />
            <output>{methods.formState.isDirty ? 'dirty' : 'pristine'}</output>
            <button type="submit">{SAVE}</button>
          </form>
        </FormProvider>
      );
    };
    render(<Empty />);
    // Act
    fireEvent.click(screen.getByRole('button', { name: SAVE }));
    // Assert
    expect(screen.getByRole('slider', { name: 'Score' })).toHaveAttribute('aria-valuenow', '5');
    await waitFor(() => expect(onValues.mock.calls[0][0]).toEqual({ score: 5 }));
    expect(screen.getByRole('status')).toHaveTextContent('pristine');
  });

  it('does not move when disabled', () => {
    // Arrange
    render(<Harness onValues={() => {}} defaultScore={20} disabled />);
    const thumb = screen.getByRole('slider', { name: 'Global evaluation' });
    // Act
    fireEvent.keyDown(thumb, { key: 'ArrowRight' });
    // Assert
    expect(thumb).toHaveAttribute('aria-valuenow', '20');
  });
});

describe('SliderFieldController validation', () => {
  it('shows the Zod message under the slider and describes the thumb with it', async () => {
    // Arrange
    const Invalid = () => {
      const methods = useForm<Values>({
        defaultValues: { score: 0 },
        resolver: zodResolver(z.object({ score: z.number().min(10, { message: 'Too low' }) })),
      });
      return (
        <FormProvider {...methods}>
          <form onSubmit={methods.handleSubmit(() => {})}>
            <SliderFieldController name="score" label="Global evaluation" />
            <button type="submit">{SAVE}</button>
          </form>
        </FormProvider>
      );
    };
    render(<Invalid />);
    // Act
    fireEvent.click(screen.getByRole('button', { name: SAVE }));
    // Assert
    expect(await screen.findByText('Too low')).toBeInTheDocument();
    expect(screen.getByRole('slider', { name: 'Global evaluation' })).toHaveAccessibleDescription('Too low');
  });

  it('validates on blur in onTouched mode, without moving the thumb', async () => {
    // Arrange
    const Touched = () => {
      const methods = useForm<Values>({
        mode: 'onTouched',
        defaultValues: { score: 0 },
        resolver: zodResolver(z.object({ score: z.number().min(10, { message: 'Too low' }) })),
      });
      return (
        <FormProvider {...methods}>
          <SliderFieldController name="score" label="Global evaluation" />
        </FormProvider>
      );
    };
    render(<Touched />);
    const thumb = screen.getByRole('slider', { name: 'Global evaluation' });
    // Act
    fireEvent.focus(thumb);
    fireEvent.blur(thumb);
    // Assert
    expect(await screen.findByText('Too low')).toBeInTheDocument();
  });
});
