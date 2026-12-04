import { act, renderHook, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import useHealthchecks, { latestInjectUpdate } from '../../../../../admin/components/common/healthchecks/useHealthchecks';
import { type HealthCheck, type Inject } from '../../../../../utils/api-types';
import { MESSAGING$ } from '../../../../../utils/Environment';

const check = (detail: HealthCheck['detail']) => ({
  type: 'PAYLOAD',
  detail,
  status: 'ERROR',
}) as HealthCheck;

const searchReturning = (data: HealthCheck[]) => vi.fn(() => Promise.resolve({ data }));

const setVisibility = (state: DocumentVisibilityState) => {
  Object.defineProperty(document, 'visibilityState', {
    configurable: true,
    get: () => state,
  });
  document.dispatchEvent(new Event('visibilitychange'));
};

describe('useHealthchecks', () => {
  afterEach(() => {
    setVisibility('visible');
  });

  it('given the same values in new objects, should not load the checks again', async () => {
    // Arrange
    const search = searchReturning([check('REVOKED')]);
    const { result, rerender } = renderHook(
      ({ refreshOn }) => useHealthchecks('simulation-1', search, refreshOn),
      { initialProps: { refreshOn: [{ updatedAt: 'a' }] as unknown[] } },
    );
    await waitFor(() => expect(result.current).toHaveLength(1));

    // Act
    rerender({ refreshOn: [{ updatedAt: 'a' }] });

    // Assert
    expect(search).toHaveBeenCalledTimes(1);
  });

  it('given an inject updated, should load the checks again', async () => {
    // Arrange
    const search = searchReturning([]);
    const { rerender } = renderHook(
      ({ refreshOn }) => useHealthchecks('simulation-1', search, refreshOn),
      { initialProps: { refreshOn: ['2026-01-01T00:00:00Z'] as unknown[] } },
    );

    // Act
    rerender({ refreshOn: ['2026-01-02T00:00:00Z'] });

    // Assert
    await waitFor(() => expect(search).toHaveBeenCalledTimes(2));
  });

  it('given the page shown again, should load the checks again', async () => {
    // Arrange
    const search = searchReturning([]);
    renderHook(() => useHealthchecks('simulation-1', search, []));
    setVisibility('hidden');
    expect(search).toHaveBeenCalledTimes(1);

    // Act
    act(() => setVisibility('visible'));

    // Assert
    await waitFor(() => expect(search).toHaveBeenCalledTimes(2));
  });

  it('given a step change signalled, should load the checks again', async () => {
    // Arrange
    const search = searchReturning([]);
    renderHook(() => useHealthchecks('simulation-1', search, []));

    // Act
    act(() => MESSAGING$.refreshHealthchecks.next());

    // Assert
    await waitFor(() => expect(search).toHaveBeenCalledTimes(2));
  });

  it('given another simulation, should not show the checks of the previous one while loading', async () => {
    // Arrange
    let resolveSecond: (value: { data: HealthCheck[] }) => void = () => {};
    const search = vi.fn((id: string) => (id === 'simulation-1'
      ? Promise.resolve({ data: [check('REVOKED')] })
      : new Promise<{ data: HealthCheck[] }>((resolve) => {
          resolveSecond = resolve;
        })));
    const { result, rerender } = renderHook(
      ({ id }) => useHealthchecks(id, search, []),
      { initialProps: { id: 'simulation-1' } },
    );
    await waitFor(() => expect(result.current).toHaveLength(1));

    // Act
    rerender({ id: 'simulation-2' });

    // Assert
    expect(result.current).toEqual([]);
    await act(async () => resolveSecond({ data: [check('EMPTY')] }));
    expect(result.current).toEqual([check('EMPTY')]);
  });
});

describe('latestInjectUpdate', () => {
  it('given injects, should return the latest update', () => {
    // Arrange
    const injects = [
      { inject_updated_at: '2026-01-02T00:00:00Z' },
      { inject_updated_at: '2026-01-03T00:00:00Z' },
      { inject_updated_at: '2026-01-01T00:00:00Z' },
    ] as Inject[];

    // Act
    const latest = latestInjectUpdate(injects);

    // Assert
    expect(latest).toBe('2026-01-03T00:00:00Z');
  });

  it('given no inject, should return an empty date', () => {
    // Act
    const latest = latestInjectUpdate([]);

    // Assert
    expect(latest).toBe('');
  });
});
