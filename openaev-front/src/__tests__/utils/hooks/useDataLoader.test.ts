import { renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import useDataLoader from '../../../utils/hooks/useDataLoader';
import { FOLLOWER_WAIT_MS } from '../../../utils/sse/SharedEventSource';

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
