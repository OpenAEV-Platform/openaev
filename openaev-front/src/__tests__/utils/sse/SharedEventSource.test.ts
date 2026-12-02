import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { CONNECTING_SIGNAL_MAX_MS, FOLLOWER_WAIT_MS, openSharedStream, REJOIN_EVERY_MS, SharedEventSource } from '../../../utils/sse/SharedEventSource';

const STREAM_URL = '/api/tenants/t1/stream';
const USER = 'user-1';

// Lets the queued microtasks and timers of the fakes run.
const flush = async () => {
  for (let i = 0; i < 5; i += 1) {
    // eslint-disable-next-line no-await-in-loop
    await new Promise(resolve => setTimeout(resolve, 0));
  }
};

class FakeEventSource {
  static readonly OPEN = 1;

  static instances: FakeEventSource[] = [];

  readonly url: string;

  readyState = 0;

  closed = false;

  onerror: ((event: Event) => void) | null = null;

  private readonly listeners = new Map<string, ((event: MessageEvent) => void)[]>();

  constructor(url: string) {
    this.url = url;
    FakeEventSource.instances.push(this);
  }

  addEventListener(type: string, listener: (event: MessageEvent) => void) {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), listener]);
  }

  emit(type: string, data?: string) {
    if (type === 'open') this.readyState = FakeEventSource.OPEN;
    this.listeners.get(type)?.forEach(listener => listener(new MessageEvent(type, { data })));
  }

  fail() {
    this.onerror?.(new Event('error'));
  }

  close() {
    this.closed = true;
    this.readyState = 2;
  }
}

// In-memory BroadcastChannel: delivers asynchronously to every other open channel of the same name.
class FakeBroadcastChannel {
  static open = new Set<FakeBroadcastChannel>();

  readonly name: string;

  onmessage: ((event: { data: unknown }) => void) | null = null;

  constructor(name: string) {
    this.name = name;
    FakeBroadcastChannel.open.add(this);
  }

  postMessage(data: unknown) {
    // A closed channel, or the channel of a frozen tab, sends nothing.
    if (!FakeBroadcastChannel.open.has(this)) return;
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

interface LockOptions {
  ifAvailable?: boolean;
  signal?: AbortSignal;
}
type LockCallback = (lock: { name: string } | null) => unknown;

// Exclusive Web Locks: one holder per name, a FIFO queue of waiters, callbacks always run asynchronously.
class FakeLockManager {
  private readonly held = new Set<string>();

  private readonly queues = new Map<string, (() => void)[]>();

  request(name: string, options: LockOptions, callback: LockCallback): Promise<unknown> {
    if (!this.held.has(name)) return this.hold(name, callback);
    if (options.ifAvailable) return Promise.resolve().then(() => callback(null));
    return new Promise((resolve, reject) => {
      const grant = () => {
        this.hold(name, callback).then(resolve, reject);
      };
      this.queues.set(name, [...(this.queues.get(name) ?? []), grant]);
      options.signal?.addEventListener('abort', () => {
        this.queues.set(name, (this.queues.get(name) ?? []).filter(waiter => waiter !== grant));
        reject(new DOMException('Aborted', 'AbortError'));
      });
    });
  }

  private async hold(name: string, callback: LockCallback) {
    this.held.add(name);
    try {
      await Promise.resolve();
      return await callback({ name });
    } finally {
      this.held.delete(name);
      const next = this.queues.get(name)?.shift();
      next?.();
    }
  }
}

describe('SharedEventSource', () => {
  // Every stream a test opens, closed after it so no pending timer leaks into the next test.
  let opened: SharedEventSource[] = [];

  beforeEach(() => {
    opened = [];
    FakeEventSource.instances = [];
    FakeBroadcastChannel.open.clear();
    vi.stubGlobal('EventSource', FakeEventSource);
    vi.stubGlobal('BroadcastChannel', FakeBroadcastChannel);
    vi.stubGlobal('navigator', { locks: new FakeLockManager() });
    localStorage.clear();
  });

  afterEach(() => {
    opened.forEach(stream => stream.close());
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  // Simulates one browser tab: its stream plus everything it received, by event type.
  const openTab = (types: string[], {
    url = STREAM_URL,
    scope = USER,
  } = {}) => {
    const received: Record<string, (string | undefined)[]> = {};
    const errors: Event[] = [];
    const stream = new SharedEventSource(url, scope);
    opened.push(stream);
    stream.onerror = event => errors.push(event);
    types.forEach((type) => {
      received[type] = [];
      stream.addEventListener(type, event => received[type].push(event.data));
    });
    return {
      stream,
      received,
      errors,
    };
  };

  it('given two tabs on the same stream, should open a single EventSource and deliver its events to both', async () => {
    // Arrange
    const leader = openTab(['open', 'message']);
    await flush();
    const follower = openTab(['open', 'message']);
    await flush();

    // Act
    FakeEventSource.instances[0].emit('open');
    FakeEventSource.instances[0].emit('message', '{"id":"1"}');
    await flush();

    // Assert
    expect(FakeEventSource.instances).toHaveLength(1);
    expect(leader.received.message).toEqual(['{"id":"1"}']);
    expect(follower.received.message).toEqual(['{"id":"1"}']);
    expect(follower.received.open.length).toBeGreaterThan(0);
  });

  it('given a tab joining a live stream, should get an open event so it loads its data', async () => {
    // Arrange
    openTab(['open']);
    await flush();
    FakeEventSource.instances[0].emit('open');
    await flush();

    // Act
    const follower = openTab(['open']);
    await flush();

    // Assert
    expect(FakeEventSource.instances).toHaveLength(1);
    expect(follower.received.open).toHaveLength(1);
  });

  it('given a tab joining before the leader stream opened, should get a single open event once it opens', async () => {
    // Arrange
    openTab(['open']);
    await flush();
    const follower = openTab(['open']);
    await flush();
    expect(follower.received.open).toHaveLength(0);

    // Act
    FakeEventSource.instances[0].emit('open');
    await flush();

    // Assert
    expect(follower.received.open).toHaveLength(1);
  });

  it('given a tab reopening its stream right after closing it as leader, should get a single open event', async () => {
    // Arrange
    const first = openTab(['open']);
    await flush();
    FakeEventSource.instances[0].emit('open');
    await flush();

    // Act
    first.stream.close();
    const second = openTab(['open']);
    await flush();
    const opensBeforeReconnect = second.received.open.length;
    FakeEventSource.instances[1].emit('open');
    await flush();

    // Assert
    expect(opensBeforeReconnect).toBe(0);
    expect(second.received.open).toHaveLength(1);
  });

  it('given the leader stream fails, should report the error to the followers', async () => {
    // Arrange
    const leader = openTab(['open']);
    await flush();
    const follower = openTab(['open']);
    await flush();

    // Act
    FakeEventSource.instances[0].fail();
    await flush();

    // Assert
    expect(leader.errors).toHaveLength(1);
    expect(follower.errors).toHaveLength(1);
    expect(follower.received.open).toHaveLength(0);
  });

  it('given a leader whose stream went silent, should reopen it when a tab joins', async () => {
    // Arrange
    vi.useFakeTimers({ toFake: ['Date'] });
    const leader = openTab(['open']);
    await flush();
    FakeEventSource.instances[0].emit('open');
    await flush();
    vi.setSystemTime(Date.now() + 10000);

    // Act
    const follower = openTab(['open']);
    await flush();
    const followerOpensBeforeReopen = follower.received.open.length;
    FakeEventSource.instances[1].emit('open');
    await flush();

    // Assert
    expect(FakeEventSource.instances).toHaveLength(2);
    expect(FakeEventSource.instances[0].closed).toBe(true);
    expect(followerOpensBeforeReopen).toBe(0);
    expect(follower.received.open).toHaveLength(1);
    expect(leader.received.open).toHaveLength(2);
  });

  it('given a leader receiving pings, should not reopen its stream when a tab joins', async () => {
    // Arrange
    vi.useFakeTimers({ toFake: ['Date'] });
    openTab(['open', 'ping']);
    await flush();
    FakeEventSource.instances[0].emit('open');
    vi.setSystemTime(Date.now() + 10000);
    FakeEventSource.instances[0].emit('ping');
    await flush();

    // Act
    const follower = openTab(['open']);
    await flush();

    // Assert
    expect(FakeEventSource.instances).toHaveLength(1);
    expect(follower.received.open).toHaveLength(1);
  });

  it('given a leader that reopens its silent stream, should keep relaying the types only followers listen to', async () => {
    // Arrange
    vi.useFakeTimers({ toFake: ['Date'] });
    openTab(['open']);
    await flush();
    FakeEventSource.instances[0].emit('open');
    await flush();
    const follower = openTab(['open', 'attack-path-version']);
    await flush();
    vi.setSystemTime(Date.now() + 10000);

    // Act
    openTab(['open']);
    await flush();
    FakeEventSource.instances[1].emit('open');
    FakeEventSource.instances[1].emit('attack-path-version', '7');
    await flush();

    // Assert
    expect(FakeEventSource.instances[0].closed).toBe(true);
    expect(follower.received['attack-path-version']).toEqual(['7']);
  });

  it('given the EventSource cannot be created, should report an error to the tab', async () => {
    // Arrange
    vi.stubGlobal('EventSource', class {
      constructor() {
        throw new SyntaxError('Invalid URL');
      }
    });

    // Act
    const tab = openTab(['open']);
    await flush();

    // Assert
    expect(tab.errors).toHaveLength(1);
    expect(tab.received.open).toHaveLength(0);
  });

  it('given an event type only a follower listens to, should still relay it', async () => {
    // Arrange
    openTab(['message']);
    await flush();
    const follower = openTab(['attack-path-version']);
    await flush();

    // Act
    FakeEventSource.instances[0].emit('attack-path-version', '42');
    await flush();

    // Assert
    expect(follower.received['attack-path-version']).toEqual(['42']);
  });

  it('given the leader closes its stream, should hand the connection over to the follower', async () => {
    // Arrange
    const leader = openTab(['message']);
    await flush();
    const follower = openTab(['message']);
    await flush();

    // Act
    leader.stream.close();
    await flush();
    FakeEventSource.instances[1].emit('message', 'after-handover');
    await flush();

    // Assert
    expect(FakeEventSource.instances).toHaveLength(2);
    expect(FakeEventSource.instances[0].closed).toBe(true);
    expect(FakeEventSource.instances[1].closed).toBe(false);
    expect(follower.received.message).toEqual(['after-handover']);
    expect(leader.received.message).toEqual([]);
  });

  it('given tabs on different tenants, should open one stream per tenant', async () => {
    // Arrange & Act
    openTab(['message'], { url: '/api/tenants/t1/stream' });
    openTab(['message'], { url: '/api/tenants/t2/stream' });
    await flush();

    // Assert
    expect(FakeEventSource.instances.map(source => source.url)).toEqual([
      '/api/tenants/t1/stream',
      '/api/tenants/t2/stream',
    ]);
  });

  it('given tabs of different users, should open one stream per user', async () => {
    // Arrange
    openTab(['message'], { scope: 'user-1' });
    const otherUser = openTab(['message'], { scope: 'user-2' });
    await flush();

    // Act
    FakeEventSource.instances[0].emit('message', 'for-user-1');
    await flush();

    // Assert
    expect(FakeEventSource.instances).toHaveLength(2);
    expect(otherUser.received.message).toEqual([]);
  });

  describe('when the leader does not answer (frozen tab)', () => {
    const tick = (ms: number) => vi.advanceTimersByTimeAsync(ms);

    // A frozen tab keeps its lock but runs no code: it neither answers nor relays anything.
    const freeze = (stream: SharedEventSource) => {
      const { channel } = stream as unknown as { channel: FakeBroadcastChannel };
      FakeBroadcastChannel.open.delete(channel);
      return () => {
        FakeBroadcastChannel.open.add(channel);
      };
    };

    beforeEach(() => {
      vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
    });

    it('given a leader that never answers, should open its own EventSource once the wait is over', async () => {
      // Arrange
      const leader = openTab(['open']);
      await tick(0);
      FakeEventSource.instances[0].emit('open');
      await tick(0);
      freeze(leader.stream);

      // Act
      const follower = openTab(['open', 'message']);
      await tick(FOLLOWER_WAIT_MS);
      FakeEventSource.instances[1].emit('open');
      FakeEventSource.instances[1].emit('message', 'own');
      await tick(0);

      // Assert
      expect(FakeEventSource.instances).toHaveLength(2);
      expect(follower.received.open).toHaveLength(1);
      expect(follower.received.message).toEqual(['own']);
    });

    it('given a leader that answers within the wait, should not open a second EventSource', async () => {
      // Arrange
      openTab(['open']);
      await tick(0);
      FakeEventSource.instances[0].emit('open');
      await tick(0);

      // Act
      const follower = openTab(['open']);
      await tick(FOLLOWER_WAIT_MS * 3);

      // Assert
      expect(FakeEventSource.instances).toHaveLength(1);
      expect(follower.received.open).toHaveLength(1);
    });

    it('given a tab closed before the wait is over, should never open its own EventSource', async () => {
      // Arrange
      const leader = openTab(['open']);
      await tick(0);
      freeze(leader.stream);
      const follower = openTab(['open']);
      await tick(0);

      // Act
      follower.stream.close();
      await tick(FOLLOWER_WAIT_MS * 3);

      // Assert
      expect(FakeEventSource.instances).toHaveLength(1);
    });

    it('given a tab on its own stream, should drop it and follow once a leader stream opens', async () => {
      // Arrange
      const leader = openTab(['open', 'message']);
      await tick(0);
      const thaw = freeze(leader.stream);
      const follower = openTab(['open', 'message']);
      await tick(FOLLOWER_WAIT_MS);
      FakeEventSource.instances[1].emit('open');
      await tick(0);

      // Act
      thaw();
      FakeEventSource.instances[0].emit('open');
      await tick(0);
      FakeEventSource.instances[0].emit('message', 'shared');
      FakeEventSource.instances[1].emit('message', 'stale');
      await tick(0);

      // Assert
      expect(FakeEventSource.instances[1].closed).toBe(true);
      expect(follower.received.open).toHaveLength(2);
      expect(follower.received.message).toEqual(['shared']);
    });

    it('given a tab on its own stream that gets the leadership, should keep a single EventSource', async () => {
      // Arrange
      const leader = openTab(['open']);
      await tick(0);
      freeze(leader.stream);
      const follower = openTab(['open', 'message']);
      await tick(FOLLOWER_WAIT_MS);

      // Act
      leader.stream.close();
      await tick(0);
      const openSources = FakeEventSource.instances.filter(source => !source.closed);
      openSources[0].emit('message', 'as-leader');
      await tick(0);

      // Assert
      expect(openSources).toHaveLength(1);
      expect(follower.received.message).toEqual(['as-leader']);
    });

    it('given a tab on its own stream, should ignore the errors of the leader stream', async () => {
      // Arrange
      const leader = openTab(['open']);
      await tick(0);
      const thaw = freeze(leader.stream);
      const follower = openTab(['open']);
      await tick(FOLLOWER_WAIT_MS);
      thaw();

      // Act
      FakeEventSource.instances[0].fail();
      await tick(0);

      // Assert
      expect(follower.errors).toHaveLength(0);
      expect(FakeEventSource.instances[1].closed).toBe(false);
    });

    it('given a tab on its own stream, should go back to the leader once it answers again', async () => {
      // Arrange
      const leader = openTab(['open', 'message']);
      await tick(0);
      FakeEventSource.instances[0].emit('open');
      await tick(0);
      const thaw = freeze(leader.stream);
      const follower = openTab(['open', 'message']);
      await tick(FOLLOWER_WAIT_MS);
      FakeEventSource.instances[1].emit('open');
      await tick(0);

      // Act
      thaw();
      // The thawed leader is live: the server pings it every second.
      await tick(REJOIN_EVERY_MS - FOLLOWER_WAIT_MS - 1);
      FakeEventSource.instances[0].emit('ping');
      await tick(FOLLOWER_WAIT_MS + 1);
      FakeEventSource.instances[0].emit('message', 'shared');
      await tick(0);

      // Assert
      expect(FakeEventSource.instances[1].closed).toBe(true);
      expect(follower.received.message).toEqual(['shared']);
    });

    it('given a tab on its own stream with a listener added twice, should deliver each event once', async () => {
      // Arrange
      const leader = openTab(['open']);
      await tick(0);
      freeze(leader.stream);
      const follower = openTab(['open', 'message']);
      await tick(FOLLOWER_WAIT_MS);
      const handled: (string | undefined)[] = [];
      const handler = (event: MessageEvent) => handled.push(event.data);

      // Act
      follower.stream.addEventListener('attack-path-version', handler);
      follower.stream.addEventListener('attack-path-version', handler);
      follower.stream.addEventListener('message', event => handled.push(`second:${event.data}`));
      FakeEventSource.instances[1].emit('attack-path-version', '7');
      FakeEventSource.instances[1].emit('message', 'm');
      await tick(0);

      // Assert
      expect(handled).toEqual(['7', 'second:m']);
      expect(follower.received.message).toEqual(['m']);
    });

    it('given a tab opening its own stream, should tell the tab a connection is starting', async () => {
      // Arrange
      const leader = openTab(['open']);
      await tick(0);
      freeze(leader.stream);
      const follower = openTab(['open', 'connecting']);

      // Act
      await tick(FOLLOWER_WAIT_MS);

      // Assert
      expect(follower.received.connecting).toHaveLength(1);
    });

    it('given a leader still connecting, should wait for it instead of opening its own stream', async () => {
      // Arrange
      openTab(['open']);
      await tick(0);
      const follower = openTab(['open', 'connecting']);
      await tick(FOLLOWER_WAIT_MS - 1);

      // Act
      await tick(FOLLOWER_WAIT_MS - 1);
      FakeEventSource.instances[0].emit('open');
      await tick(0);

      // Assert
      expect(FakeEventSource.instances).toHaveLength(1);
      expect(follower.received.connecting.length).toBeGreaterThan(0);
      expect(follower.received.open).toHaveLength(1);
    });

    it('given a leader that stays connecting, should end up opening its own stream', async () => {
      // Arrange
      openTab(['open']);
      await tick(0);
      openTab(['open']);

      // Act
      await tick(CONNECTING_SIGNAL_MAX_MS + FOLLOWER_WAIT_MS + 1000);

      // Assert
      expect(FakeEventSource.instances).toHaveLength(2);
    });

    it('given a leader frozen while connecting, should open its own stream once its signal stops', async () => {
      // Arrange
      const leader = openTab(['open']);
      await tick(0);
      openTab(['open']);
      await tick(FOLLOWER_WAIT_MS * 2);
      expect(FakeEventSource.instances).toHaveLength(1);

      // Act
      freeze(leader.stream);
      await tick(FOLLOWER_WAIT_MS + 1000);

      // Assert
      expect(FakeEventSource.instances).toHaveLength(2);
    });

    it('given a tab on its own stream, should report its errors', async () => {
      // Arrange
      const leader = openTab(['open']);
      await tick(0);
      freeze(leader.stream);
      const follower = openTab(['open']);
      await tick(FOLLOWER_WAIT_MS);

      // Act
      FakeEventSource.instances[1].fail();
      await tick(0);

      // Assert
      expect(follower.errors).toHaveLength(1);
    });
  });

  describe('choosing how to share the stream', () => {
    it('given no Web Locks and a localStorage that refuses writes, should open a plain EventSource', () => {
      // Arrange
      vi.stubGlobal('navigator', {});
      const setItem = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
        throw new DOMException('Quota exceeded', 'QuotaExceededError');
      });

      // Act
      let stream;
      try {
        stream = openSharedStream(STREAM_URL, USER);
      } finally {
        setItem.mockRestore();
      }

      // Assert
      expect(stream).toBeInstanceOf(FakeEventSource);
    });

    it('given no Web Locks and a writable localStorage, should share the stream', () => {
      // Arrange
      vi.stubGlobal('navigator', {});

      // Act
      const stream = openSharedStream(STREAM_URL, USER);

      // Assert
      expect(stream).toBeInstanceOf(SharedEventSource);
      stream.close();
    });
  });

  describe('without Web Locks (insecure context)', () => {
    const tick = (ms: number) => vi.advanceTimersByTimeAsync(ms);

    beforeEach(() => {
      vi.stubGlobal('navigator', {});
      vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
    });

    it('given two tabs, should open a single EventSource and deliver its events to both', async () => {
      // Arrange
      const leader = openTab(['message']);
      await tick(200);
      const follower = openTab(['message']);
      await tick(2000);

      // Act
      FakeEventSource.instances[0].emit('message', 'shared');
      await tick(0);

      // Assert
      expect(FakeEventSource.instances).toHaveLength(1);
      expect(leader.received.message).toEqual(['shared']);
      expect(follower.received.message).toEqual(['shared']);
    });

    it('given the leader closes its stream, should hand the connection over to the follower', async () => {
      // Arrange
      const leader = openTab(['message']);
      await tick(200);
      const follower = openTab(['message']);
      await tick(200);

      // Act
      leader.stream.close();
      await tick(2000);
      FakeEventSource.instances[1].emit('message', 'after-handover');
      await tick(0);

      // Assert
      expect(FakeEventSource.instances).toHaveLength(2);
      expect(FakeEventSource.instances[0].closed).toBe(true);
      expect(follower.received.message).toEqual(['after-handover']);
    });

    it('given a leader whose lease was taken over, should step down', async () => {
      // Arrange
      openTab(['message']);
      await tick(200);
      const key = `openaev-stream:${USER}:${STREAM_URL}`;

      // Act
      localStorage.setItem(key, JSON.stringify({
        owner: 'another-tab',
        expires: Date.now() + 60000,
      }));
      await tick(1500);

      // Assert
      expect(FakeEventSource.instances[0].closed).toBe(true);
    });
  });
});
