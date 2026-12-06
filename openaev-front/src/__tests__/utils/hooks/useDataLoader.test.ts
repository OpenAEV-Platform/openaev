import { renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MESSAGING$ } from '../../../utils/Environment';
import useDataLoader from '../../../utils/hooks/useDataLoader';
import { FOLLOWER_WAIT_MS } from '../../../utils/sse/SharedEventSource';
import { PROBE_TIMEOUT_MS, REFUSED_STREAM_DELAY } from '../../../utils/sse/streamRefusal';

vi.mock('../../../store', () => ({
  store: {
    getState: () => ({ app: { get: () => ({ user: 'user-1' }) } }),
    dispatch: vi.fn(),
  },
}));

vi.mock('../../../utils/Action', () => ({ buildUri: (uri: string) => uri }));

class FakeEventSource {
  static readonly OPEN = 1;

  static instances: FakeEventSource[] = [];

  readyState = 0;

  closed = false;

  // False for a tab that follows the stream of another tab.
  static leader = true;

  onerror: ((event: Event) => void) | null = null;

  private readonly listeners = new Map<string, ((event: MessageEvent) => void)[]>();

  constructor() {
    FakeEventSource.instances.push(this);
  }

  addEventListener(type: string, listener: (event: MessageEvent) => void) {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), listener]);
  }

  emit(type: string, data?: string) {
    if (type === 'open') this.readyState = FakeEventSource.OPEN;
    this.listeners.get(type)?.forEach(listener => listener(new MessageEvent(type, { data })));
  }

  isLeader() {
    return FakeEventSource.leader;
  }

  close() {
    this.closed = true;
  }
}

// No other tab answers on the channel.
class SilentBroadcastChannel {
  onmessage: unknown = null;

  postMessage() {}

  close() {}
}

describe('useDataLoader on a shared stream whose leader never answers', () => {
  beforeEach(() => {
    FakeEventSource.instances = [];
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
    vi.stubGlobal('EventSource', FakeEventSource);
    vi.stubGlobal('BroadcastChannel', SilentBroadcastChannel);
    // A frozen leader: it holds the lock for good, so this tab never gets it.
    vi.stubGlobal('navigator', { locks: { request: () => new Promise(() => {}) } });
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('given its own stream is slow to send its first ping, should not recycle it', async () => {
    // Arrange
    const loader = vi.fn();
    const { unmount } = renderHook(() => useDataLoader(loader));
    await vi.advanceTimersByTimeAsync(FOLLOWER_WAIT_MS);
    expect(FakeEventSource.instances).toHaveLength(1);
    const own = FakeEventSource.instances[0];

    // Act: the server is slow, the stream opens 2.2 s after the tab opened it and pings 1 s later,
    // after the watchdog tick at 6 s.
    await vi.advanceTimersByTimeAsync(2200);
    own.emit('open');
    await vi.advanceTimersByTimeAsync(1000);
    own.emit('ping');
    await vi.advanceTimersByTimeAsync(3000);

    // Assert
    expect(FakeEventSource.instances).toHaveLength(1);
    expect(own.closed).toBe(false);
    expect(loader).toHaveBeenCalled();
    unmount();
  });
});

describe('useDataLoader on a stream the platform refuses', () => {
  beforeEach(() => {
    FakeEventSource.instances = [];
    FakeEventSource.leader = true;
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
    vi.stubGlobal('EventSource', FakeEventSource);
    vi.stubGlobal('BroadcastChannel', undefined);
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('given a stream that never opened and a 429 answer, should notify once and retry after 30 s', async () => {
    // Arrange
    const fetchMock = vi.fn().mockResolvedValue({ status: 429 });
    vi.stubGlobal('fetch', fetchMock);
    const notify = vi.spyOn(MESSAGING$, 'notifyError').mockImplementation(() => {});
    const { unmount } = renderHook(() => useDataLoader(vi.fn()));
    expect(FakeEventSource.instances).toHaveLength(1);

    // Act
    FakeEventSource.instances[0].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(2500);

    // Assert
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(notify).toHaveBeenCalledTimes(1);
    expect(FakeEventSource.instances).toHaveLength(1);
    await vi.advanceTimersByTimeAsync(28000);
    expect(FakeEventSource.instances).toHaveLength(2);
    unmount();
  });

  it('given a stream that never opened and another status, should retry after 2 s without a notice', async () => {
    // Arrange
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ status: 200 }));
    const notify = vi.spyOn(MESSAGING$, 'notifyError').mockImplementation(() => {});
    const { unmount } = renderHook(() => useDataLoader(vi.fn()));

    // Act
    FakeEventSource.instances[0].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(2500);

    // Assert
    expect(notify).not.toHaveBeenCalled();
    expect(FakeEventSource.instances).toHaveLength(2);
    unmount();
  });

  it('given a probe that never answers, should schedule the reconnect at the normal delay', async () => {
    // Arrange: a request that only ends when it is aborted
    const fetchMock = vi.fn((_url: string, init: RequestInit) => new Promise((_resolve, reject) => {
      init.signal?.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')));
    }));
    vi.stubGlobal('fetch', fetchMock);
    const notify = vi.spyOn(MESSAGING$, 'notifyError').mockImplementation(() => {});
    const { unmount } = renderHook(() => useDataLoader(vi.fn()));

    // Act
    FakeEventSource.instances[0].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(PROBE_TIMEOUT_MS - 100);
    expect(FakeEventSource.instances).toHaveLength(1);
    await vi.advanceTimersByTimeAsync(100 + 2500);

    // Assert
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(notify).not.toHaveBeenCalled();
    expect(FakeEventSource.instances).toHaveLength(2);
    unmount();
  });

  it('given a notice that fails to show, should still retry after 30 s', async () => {
    // Arrange
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ status: 429 }));
    vi.spyOn(MESSAGING$, 'notifyError').mockImplementation(() => {
      throw new Error('notice failed');
    });
    const { unmount } = renderHook(() => useDataLoader(vi.fn()));
    // A stream that opened before it failed is not probed, so the next failure is the first probe.
    FakeEventSource.instances[0].emit('open');
    FakeEventSource.instances[0].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(2500);
    expect(FakeEventSource.instances).toHaveLength(2);

    // Act
    FakeEventSource.instances[1].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(2500);
    expect(FakeEventSource.instances).toHaveLength(2);
    await vi.advanceTimersByTimeAsync(REFUSED_STREAM_DELAY - 2500 + 100);

    // Assert
    expect(FakeEventSource.instances).toHaveLength(3);
    unmount();
  });

  it('given a tab that follows the stream of another tab, should not probe', async () => {
    // Arrange
    const fetchMock = vi.fn().mockResolvedValue({ status: 429 });
    vi.stubGlobal('fetch', fetchMock);
    FakeEventSource.leader = false;
    const { unmount } = renderHook(() => useDataLoader(vi.fn()));

    // Act
    FakeEventSource.instances[0].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(2500);

    // Assert
    expect(fetchMock).not.toHaveBeenCalled();
    expect(FakeEventSource.instances).toHaveLength(2);
    unmount();
  });

  it('given a stream that opened before it failed, should not probe', async () => {
    // Arrange
    const fetchMock = vi.fn().mockResolvedValue({ status: 429 });
    vi.stubGlobal('fetch', fetchMock);
    const { unmount } = renderHook(() => useDataLoader(vi.fn()));
    FakeEventSource.instances[0].emit('open');

    // Act
    FakeEventSource.instances[0].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(2500);

    // Assert
    expect(fetchMock).not.toHaveBeenCalled();
    expect(FakeEventSource.instances).toHaveLength(2);
    unmount();
  });

  it('given the tab left during the probe, should abort it and neither notify nor reconnect', async () => {
    // Arrange
    let answer: (value: { status: number }) => void = () => {};
    let probeSignal: AbortSignal | null | undefined;
    vi.stubGlobal('fetch', vi.fn((_url: string, init: RequestInit) => new Promise((resolve) => {
      probeSignal = init.signal;
      answer = resolve;
    })));
    const notify = vi.spyOn(MESSAGING$, 'notifyError').mockImplementation(() => {});
    const { unmount } = renderHook(() => useDataLoader(vi.fn()));
    FakeEventSource.instances[0].onerror?.(new Event('error'));

    // Act
    unmount();
    const abortedOnLeaving = probeSignal?.aborted;
    answer({ status: 429 });
    await vi.advanceTimersByTimeAsync(40000);

    // Assert
    expect(abortedOnLeaving).toBe(true);
    expect(notify).not.toHaveBeenCalled();
    expect(FakeEventSource.instances).toHaveLength(1);
  });

  it('given a second refusal after the stream opened again, should notify again', async () => {
    // Arrange
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ status: 429 }));
    const notify = vi.spyOn(MESSAGING$, 'notifyError').mockImplementation(() => {});
    const { unmount } = renderHook(() => useDataLoader(vi.fn()));
    FakeEventSource.instances[0].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(REFUSED_STREAM_DELAY + 100);
    expect(notify).toHaveBeenCalledTimes(1);
    FakeEventSource.instances[1].emit('open');
    FakeEventSource.instances[1].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(2500);

    // Act
    FakeEventSource.instances[2].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(100);

    // Assert
    expect(notify).toHaveBeenCalledTimes(2);
    unmount();
  });
});
