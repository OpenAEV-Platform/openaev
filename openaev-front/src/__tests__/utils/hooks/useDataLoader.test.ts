import { renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MESSAGING$ } from '../../../utils/Environment';
import useDataLoader from '../../../utils/hooks/useDataLoader';
import { FOLLOWER_WAIT_MS } from '../../../utils/sse/SharedEventSource';
import { PROBE_TIMEOUT_MS, REFUSED_STREAM_DELAY } from '../../../utils/sse/streamRefusal';
import { resetStreamRefusals, shareStreamRefusal } from '../../../utils/sse/streamRefusalDeadline';

// The account logged in the tab, switched by a test that logs another one in.
const logged = vi.hoisted(() => ({ user: 'user-1' }));

vi.mock('../../../store', () => ({
  store: {
    getState: () => ({ app: { get: () => ({ user: logged.user }) } }),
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

// No deadline of an earlier test, in memory or in storage, is carried into the next one.
beforeEach(() => {
  resetStreamRefusals();
});

afterEach(() => {
  resetStreamRefusals();
});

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

describe('useDataLoader on a first load whose stream is refused', () => {
  beforeEach(() => {
    FakeEventSource.instances = [];
    FakeEventSource.leader = true;
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
    vi.stubGlobal('EventSource', FakeEventSource);
    vi.stubGlobal('BroadcastChannel', undefined);
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ status: 429 }));
    // The first load of a page: nothing opened yet.
    vi.resetModules();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('given a refusal at load, should run every loader once, the one mounted later included', async () => {
    // Arrange
    const { default: freshUseDataLoader } = await import('../../../utils/hooks/useDataLoader');
    const { MESSAGING$: freshMessaging } = await import('../../../utils/Environment');
    vi.spyOn(freshMessaging, 'notifyError').mockImplementation(() => {});
    const first = vi.fn();
    const second = vi.fn();
    const mountedFirst = renderHook(() => freshUseDataLoader(first));

    // Act
    FakeEventSource.instances[0].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(100);
    const mountedSecond = renderHook(() => freshUseDataLoader(second));
    await vi.advanceTimersByTimeAsync(100);

    // Assert
    expect(first).toHaveBeenCalledTimes(1);
    expect(second).toHaveBeenCalledTimes(1);
    mountedFirst.unmount();
    mountedSecond.unmount();
  });

  it('given a refusal at load and an open later, should reload every loader as after any open', async () => {
    // Arrange
    const { default: freshUseDataLoader } = await import('../../../utils/hooks/useDataLoader');
    const { MESSAGING$: freshMessaging } = await import('../../../utils/Environment');
    vi.spyOn(freshMessaging, 'notifyError').mockImplementation(() => {});
    const loader = vi.fn();
    const mounted = renderHook(() => freshUseDataLoader(loader));
    FakeEventSource.instances[0].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(REFUSED_STREAM_DELAY + 100);
    expect(loader).toHaveBeenCalledTimes(1);

    // Act
    FakeEventSource.instances[1].emit('open');

    // Assert
    expect(loader).toHaveBeenCalledTimes(2);
    mounted.unmount();
  });

  it('given every screen left with no cooldown, should load a screen mounted next to a new one at once', async () => {
    // Arrange: a first screen saw the stream open, then every screen left
    const { default: freshUseDataLoader } = await import('../../../utils/hooks/useDataLoader');
    const first = vi.fn();
    const mountedFirst = renderHook(() => freshUseDataLoader(first));
    FakeEventSource.instances[0].emit('open');
    mountedFirst.unmount();
    const second = vi.fn();
    const mountedSecond = renderHook(() => freshUseDataLoader(second));

    // Act: a screen mounts while the new connection is not open yet
    const third = vi.fn();
    const mountedThird = renderHook(() => freshUseDataLoader(third));
    await vi.advanceTimersByTimeAsync(100);

    // Assert
    expect(third).toHaveBeenCalledTimes(1);
    mountedSecond.unmount();
    mountedThird.unmount();
  });

  it('given a stream opened earlier and every screen left, should load a screen mounted when the new stream is refused', async () => {
    // Arrange: a first screen saw the stream open, then every screen left outside a cooldown
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ status: 429 }));
    const { default: freshUseDataLoader } = await import('../../../utils/hooks/useDataLoader');
    const { MESSAGING$: freshMessaging } = await import('../../../utils/Environment');
    vi.spyOn(freshMessaging, 'notifyError').mockImplementation(() => {});
    const mountedFirst = renderHook(() => freshUseDataLoader(vi.fn()));
    FakeEventSource.instances[0].emit('open');
    mountedFirst.unmount();
    const loader = vi.fn();
    const mounted = renderHook(() => freshUseDataLoader(loader));

    // Act: the new stream is refused
    FakeEventSource.instances[1].onerror?.(new Event('error'));
    await vi.advanceTimersByTimeAsync(100);

    // Assert
    expect(loader).toHaveBeenCalledTimes(1);
    mounted.unmount();
  });
});

describe('useDataLoader on a plain stream during a refusal cooldown', () => {
  beforeEach(() => {
    FakeEventSource.instances = [];
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
    vi.stubGlobal('EventSource', FakeEventSource);
    vi.stubGlobal('BroadcastChannel', undefined);
    vi.resetModules();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('given a deadline in storage, should open nothing before it and run the loader once', async () => {
    // Arrange
    shareStreamRefusal('user-1', Date.now() + REFUSED_STREAM_DELAY);
    const { default: freshUseDataLoader } = await import('../../../utils/hooks/useDataLoader');
    const { MESSAGING$: freshMessaging } = await import('../../../utils/Environment');
    const notify = vi.spyOn(freshMessaging, 'notifyError').mockImplementation(() => {});
    const loader = vi.fn();

    // Act
    const mounted = renderHook(() => freshUseDataLoader(loader));
    await vi.advanceTimersByTimeAsync(REFUSED_STREAM_DELAY - 1000);
    const openedBefore = FakeEventSource.instances.length;
    await vi.advanceTimersByTimeAsync(1500);

    // Assert
    expect(openedBefore).toBe(0);
    expect(FakeEventSource.instances).toHaveLength(1);
    expect(loader).toHaveBeenCalledTimes(1);
    expect(notify).toHaveBeenCalledTimes(1);
    mounted.unmount();
  });
});

// Delivers asynchronously to every other open channel of the same name, as a browser does.
class FakeBroadcastChannel {
  static open = new Set<FakeBroadcastChannel>();

  readonly name: string;

  onmessage: ((event: { data: unknown }) => void) | null = null;

  constructor(name: string) {
    this.name = name;
    FakeBroadcastChannel.open.add(this);
  }

  postMessage(data: unknown) {
    FakeBroadcastChannel.open.forEach((other) => {
      if (other !== this && other.name === this.name) {
        queueMicrotask(() => {
          if (FakeBroadcastChannel.open.has(other)) other.onmessage?.({ data });
        });
      }
    });
  }

  close() {
    FakeBroadcastChannel.open.delete(this);
  }
}

describe('useDataLoader on the shared stream during a refusal cooldown', () => {
  beforeEach(() => {
    FakeEventSource.instances = [];
    FakeBroadcastChannel.open.clear();
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
    vi.stubGlobal('EventSource', FakeEventSource);
    vi.stubGlobal('BroadcastChannel', FakeBroadcastChannel);
    // A frozen leader: it holds the lock for good, so this tab never opens a stream during the test.
    vi.stubGlobal('navigator', { locks: { request: () => new Promise(() => {}) } });
    // The first load of a page: nothing opened yet.
    vi.resetModules();
  });

  afterEach(() => {
    FakeBroadcastChannel.open.clear();
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('given a deadline shared by another tab after the mount, should run the loader once', async () => {
    // Arrange
    const { default: freshUseDataLoader } = await import('../../../utils/hooks/useDataLoader');
    const loader = vi.fn();
    const mounted = renderHook(() => freshUseDataLoader(loader));
    await vi.advanceTimersByTimeAsync(100);
    expect(loader).not.toHaveBeenCalled();

    // Act: another tab shares the deadline on the channel of the account
    const otherTab = new FakeBroadcastChannel('openaev-stream-refusal:user-1');
    otherTab.postMessage({ until: Date.now() + REFUSED_STREAM_DELAY });
    await vi.advanceTimersByTimeAsync(100);

    // Assert
    expect(loader).toHaveBeenCalledTimes(1);
    mounted.unmount();
    otherTab.close();
  });

  it('given a deadline shared by another tab, should show the notice once', async () => {
    // Arrange
    const { default: freshUseDataLoader } = await import('../../../utils/hooks/useDataLoader');
    const { MESSAGING$: freshMessaging } = await import('../../../utils/Environment');
    const notify = vi.spyOn(freshMessaging, 'notifyError').mockImplementation(() => {});
    const mounted = renderHook(() => freshUseDataLoader(vi.fn()));
    await vi.advanceTimersByTimeAsync(100);
    const otherTab = new FakeBroadcastChannel('openaev-stream-refusal:user-1');

    // Act: the deadline is shared twice, the second one later
    otherTab.postMessage({ until: Date.now() + REFUSED_STREAM_DELAY });
    await vi.advanceTimersByTimeAsync(100);
    otherTab.postMessage({ until: Date.now() + REFUSED_STREAM_DELAY + 5000 });
    await vi.advanceTimersByTimeAsync(100);

    // Assert
    expect(notify).toHaveBeenCalledTimes(1);
    mounted.unmount();
    otherTab.close();
  });

  it('given a screen mounted again during the cooldown, should not show the notice again', async () => {
    // Arrange
    shareStreamRefusal('user-1', Date.now() + REFUSED_STREAM_DELAY);
    const { default: freshUseDataLoader } = await import('../../../utils/hooks/useDataLoader');
    const { MESSAGING$: freshMessaging } = await import('../../../utils/Environment');
    const notify = vi.spyOn(freshMessaging, 'notifyError').mockImplementation(() => {});
    const mountedFirst = renderHook(() => freshUseDataLoader(vi.fn()));
    await vi.advanceTimersByTimeAsync(100);
    mountedFirst.unmount();
    expect(notify).toHaveBeenCalledTimes(1);

    // Act: every screen left, a screen mounts again while the deadline has not passed
    const mounted = renderHook(() => freshUseDataLoader(vi.fn()));
    await vi.advanceTimersByTimeAsync(100);

    // Assert
    expect(notify).toHaveBeenCalledTimes(1);
    mounted.unmount();
  });

  it('given every screen left after the cooldown, should show the notice of a new refusal', async () => {
    // Arrange
    shareStreamRefusal('user-1', Date.now() + REFUSED_STREAM_DELAY);
    const { default: freshUseDataLoader } = await import('../../../utils/hooks/useDataLoader');
    const { MESSAGING$: freshMessaging } = await import('../../../utils/Environment');
    const notify = vi.spyOn(freshMessaging, 'notifyError').mockImplementation(() => {});
    const mountedFirst = renderHook(() => freshUseDataLoader(vi.fn()));
    await vi.advanceTimersByTimeAsync(REFUSED_STREAM_DELAY + 100);
    mountedFirst.unmount();
    expect(notify).toHaveBeenCalledTimes(1);

    // Act: the account is refused again, a screen mounts
    shareStreamRefusal('user-1', Date.now() + REFUSED_STREAM_DELAY);
    const mounted = renderHook(() => freshUseDataLoader(vi.fn()));
    await vi.advanceTimersByTimeAsync(100);

    // Assert
    expect(notify).toHaveBeenCalledTimes(2);
    mounted.unmount();
  });

  it('given another account logged in during the cooldown of the first, should show its own notice', async () => {
    // Arrange
    shareStreamRefusal('user-1', Date.now() + REFUSED_STREAM_DELAY);
    const { default: freshUseDataLoader } = await import('../../../utils/hooks/useDataLoader');
    const { MESSAGING$: freshMessaging } = await import('../../../utils/Environment');
    const notify = vi.spyOn(freshMessaging, 'notifyError').mockImplementation(() => {});
    const mountedFirst = renderHook(() => freshUseDataLoader(vi.fn()));
    await vi.advanceTimersByTimeAsync(100);
    mountedFirst.unmount();
    expect(notify).toHaveBeenCalledTimes(1);

    // Act: another account, refused too, mounts a screen in the same page
    logged.user = 'user-2';
    try {
      shareStreamRefusal('user-2', Date.now() + REFUSED_STREAM_DELAY);
      const mounted = renderHook(() => freshUseDataLoader(vi.fn()));
      await vi.advanceTimersByTimeAsync(100);
      mounted.unmount();
    } finally {
      logged.user = 'user-1';
    }

    // Assert
    expect(notify).toHaveBeenCalledTimes(2);
  });

  it('given a screen mounted again during the cooldown, should run its loader once', async () => {
    // Arrange
    shareStreamRefusal('user-1', Date.now() + REFUSED_STREAM_DELAY);
    const { default: freshUseDataLoader } = await import('../../../utils/hooks/useDataLoader');
    const first = vi.fn();
    const mountedFirst = renderHook(() => freshUseDataLoader(first));
    await vi.advanceTimersByTimeAsync(100);
    expect(first).toHaveBeenCalledTimes(1);
    mountedFirst.unmount();

    // Act: every screen left, a screen mounts again while the deadline has not passed
    const second = vi.fn();
    const mountedSecond = renderHook(() => freshUseDataLoader(second));
    await vi.advanceTimersByTimeAsync(100);

    // Assert
    expect(second).toHaveBeenCalledTimes(1);
    mountedSecond.unmount();
  });
});

// How the tab holds the stream: on its own (no BroadcastChannel), as the leader of the shared one, or as
// a follower of a tab that holds the lock.
const leadAtOnce = () => ({ request: vi.fn((_name: string, _options: unknown, lead: () => Promise<void>) => lead()) });
const neverLead = () => ({ request: vi.fn(() => new Promise(() => {})) });
type LockManagerFake = ReturnType<typeof leadAtOnce> | ReturnType<typeof neverLead>;
const sharedTabs = [
  {
    kind: 'the leader of a shared stream',
    locks: leadAtOnce,
  },
  {
    kind: 'a follower of a shared stream',
    locks: neverLead,
  },
];
const everyTab = [
  {
    kind: 'a plain stream',
    locks: undefined,
  },
  ...sharedTabs,
];

describe('useDataLoader while the account waits for a refusal deadline', () => {
  beforeEach(() => {
    FakeEventSource.instances = [];
    FakeBroadcastChannel.open.clear();
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
    vi.stubGlobal('EventSource', FakeEventSource);
    vi.resetModules();
    shareStreamRefusal('user-1', Date.now() + REFUSED_STREAM_DELAY);
  });

  afterEach(() => {
    FakeBroadcastChannel.open.clear();
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  const mount = async (locks: (() => LockManagerFake) | undefined) => {
    const lockManager = locks?.();
    vi.stubGlobal('BroadcastChannel', lockManager === undefined ? undefined : FakeBroadcastChannel);
    vi.stubGlobal('navigator', { locks: lockManager });
    const fresh = await import('../../../utils/hooks/useDataLoader');
    const { MESSAGING$: freshMessaging } = await import('../../../utils/Environment');
    vi.spyOn(freshMessaging, 'notifyError').mockImplementation(() => {});
    return {
      mounted: renderHook(() => fresh.default(vi.fn())),
      isStreamHealthy: fresh.isStreamHealthy,
      lockManager,
    };
  };

  it.each(everyTab)('given $kind, should report the stream unhealthy before the deadline', async ({ locks }) => {
    // Arrange
    const { mounted, isStreamHealthy } = await mount(locks);

    // Act
    await vi.advanceTimersByTimeAsync(REFUSED_STREAM_DELAY / 3);

    // Assert
    expect(isStreamHealthy()).toBe(false);
    mounted.unmount();
  });

  it.each(everyTab)('given $kind past the deadline, should report a pinging stream healthy', async ({ locks }) => {
    // Arrange
    const { mounted, isStreamHealthy } = await mount(locks);
    await vi.advanceTimersByTimeAsync(REFUSED_STREAM_DELAY + FOLLOWER_WAIT_MS + 100);

    // Act
    FakeEventSource.instances.at(-1)?.emit('open');
    FakeEventSource.instances.at(-1)?.emit('ping');

    // Assert
    expect(FakeEventSource.instances).toHaveLength(1);
    expect(isStreamHealthy()).toBe(true);
    mounted.unmount();
  });

  it.each(sharedTabs)('given $kind, should keep one connection until the deadline', async ({ locks }) => {
    // Arrange
    const { mounted, lockManager } = await mount(locks);

    // Act
    await vi.advanceTimersByTimeAsync(REFUSED_STREAM_DELAY - 1000);

    // Assert
    expect(lockManager?.request).toHaveBeenCalledTimes(1);
    mounted.unmount();
  });
});

describe('useDataLoader in a browser that refuses to create a channel', () => {
  // BroadcastChannel exists, but its constructor throws where site data is blocked or the frame is sandboxed.
  class RefusedBroadcastChannel {
    constructor() {
      throw new DOMException('Blocked', 'SecurityError');
    }
  }

  beforeEach(() => {
    FakeEventSource.instances = [];
    FakeEventSource.leader = true;
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
    vi.stubGlobal('EventSource', FakeEventSource);
    vi.stubGlobal('BroadcastChannel', RefusedBroadcastChannel);
    // The first load of a page: nothing opened yet.
    vi.resetModules();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('given a mount, should open a stream for the tab and run the loader when it opens', async () => {
    // Arrange
    const { default: freshUseDataLoader } = await import('../../../utils/hooks/useDataLoader');
    const loader = vi.fn();

    // Act
    const mounted = renderHook(() => freshUseDataLoader(loader));
    FakeEventSource.instances.at(-1)?.emit('open');
    await vi.advanceTimersByTimeAsync(100);

    // Assert
    expect(FakeEventSource.instances).toHaveLength(1);
    expect(loader).toHaveBeenCalledTimes(1);
    mounted.unmount();
  });
});
