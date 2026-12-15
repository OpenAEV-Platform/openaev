import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { CONNECTING_SIGNAL_MAX_MS, FOLLOWER_WAIT_MS, openSharedStream, REJOIN_EVERY_MS, SharedEventSource } from '../../../utils/sse/SharedEventSource';
import { resetStreamRefusals, shareStreamRefusal, streamRefusalWait } from '../../../utils/sse/streamRefusalDeadline';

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
    resetStreamRefusals();
  });

  afterEach(() => {
    opened.forEach(stream => stream.close());
    resetStreamRefusals();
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

  const REFUSAL_MS = 300;

  it('given the leader was refused, should not open a stream in any tab before the shared deadline', async () => {
    // Arrange
    const leader = openTab(['message']);
    await flush();
    openTab(['message']);
    await flush();
    expect(FakeEventSource.instances).toHaveLength(1);

    // Act: the leader's stream fails, the refusal is shared, and the leadership changes hands
    FakeEventSource.instances[0].fail();
    shareStreamRefusal(USER, Date.now() + REFUSAL_MS);
    leader.stream.close();
    await flush();

    // Assert
    expect(FakeEventSource.instances).toHaveLength(1);
    await new Promise(resolve => setTimeout(resolve, REFUSAL_MS + 100));
    expect(FakeEventSource.instances).toHaveLength(2);
  });

  it('given a tab opened during the cooldown, should wait for the same deadline and report the refusal', async () => {
    // Arrange
    shareStreamRefusal(USER, Date.now() + REFUSAL_MS);
    const refusedEvents: Event[] = [];

    // Act
    const tab = openTab([]);
    tab.stream.addEventListener('refused', event => refusedEvents.push(event));
    await flush();

    // Assert
    expect(FakeEventSource.instances).toHaveLength(0);
    expect(refusedEvents).toHaveLength(1);
    await new Promise(resolve => setTimeout(resolve, REFUSAL_MS + 100));
    expect(FakeEventSource.instances).toHaveLength(1);
  });

  // A second copy of the deadline module: what another page of the same browser runs.
  const otherPage = async () => {
    vi.resetModules();
    return import('../../../utils/sse/streamRefusalDeadline');
  };

  it('given a tab loaded after another page recorded a refusal, should wait for the deadline and report the refusal', async () => {
    // Arrange
    const other = await otherPage();
    other.shareStreamRefusal(USER, Date.now() + REFUSAL_MS);
    await flush();
    const refusedEvents: Event[] = [];

    // Act: this page starts afterwards, so the channel has nothing to tell it
    const tab = openTab([]);
    tab.stream.addEventListener('refused', event => refusedEvents.push(event));
    await flush();

    // Assert
    expect(FakeEventSource.instances).toHaveLength(0);
    expect(refusedEvents).toHaveLength(1);
    await new Promise(resolve => setTimeout(resolve, REFUSAL_MS + 100));
    expect(FakeEventSource.instances).toHaveLength(1);
    other.resetStreamRefusals();
  });

  it('given a refusal that reaches the tabs only through the channel, should open no stream in any tab before the deadline', async () => {
    // Arrange: storage refuses every access, so the channel is the only way the deadline travels
    const blocked = () => {
      throw new DOMException('Blocked', 'SecurityError');
    };
    const spies = [
      vi.spyOn(localStorage, 'getItem').mockImplementation(blocked),
      vi.spyOn(localStorage, 'setItem').mockImplementation(blocked),
    ];
    const other = await otherPage();
    try {
      const leader = openTab(['message']);
      await flush();
      openTab(['message']);
      await flush();
      expect(FakeEventSource.instances).toHaveLength(1);

      // Act: another page shares the refusal, then the leader's stream fails and the leadership changes hands
      other.shareStreamRefusal(USER, Date.now() + REFUSAL_MS);
      await flush();
      FakeEventSource.instances[0].fail();
      leader.stream.close();
      await flush();

      // Assert
      expect(FakeEventSource.instances).toHaveLength(1);
      await new Promise(resolve => setTimeout(resolve, REFUSAL_MS + 100));
      expect(FakeEventSource.instances).toHaveLength(2);
    } finally {
      spies.forEach(spy => spy.mockRestore());
      other.resetStreamRefusals();
    }
  });

  it('given a deadline that is not finite or too far, should ignore it', async () => {
    // Arrange
    const channel = new FakeBroadcastChannel(`openaev-stream-refusal:${USER}`);
    const tab = openTab([]);
    await flush();
    expect(FakeEventSource.instances).toHaveLength(1);

    // Act
    channel.postMessage({ until: Number.POSITIVE_INFINITY });
    channel.postMessage({ until: 'soon' });
    channel.postMessage(null);
    channel.postMessage({ until: Date.now() + 3600000 });
    await flush();

    // Assert: none of the four messages defers anything (a far value is discarded, not clamped)
    expect(streamRefusalWait(USER)).toBe(0);
    tab.stream.close();
  });

  it('given a deadline that has passed when the message arrives, should not report a refusal', async () => {
    // Arrange
    const channel = new FakeBroadcastChannel(`openaev-stream-refusal:${USER}`);
    const tab = openTab([]);
    const refusedEvents: Event[] = [];
    tab.stream.addEventListener('refused', event => refusedEvents.push(event));
    await flush();

    // Act: a message whose cooldown ended before this tab received it
    channel.postMessage({ until: Date.now() - REFUSAL_MS });
    await flush();

    // Assert
    expect(refusedEvents).toHaveLength(0);
    expect(streamRefusalWait(USER)).toBe(0);
    // Witness: a deadline ahead of now on the same channel reports the refusal
    channel.postMessage({ until: Date.now() + REFUSAL_MS });
    await flush();
    expect(refusedEvents).toHaveLength(1);
    tab.stream.close();
  });

  it('given a far deadline in storage, should open at once and remove the stored value', async () => {
    // Arrange
    const key = `openaev-stream-refusal:${USER}`;
    localStorage.setItem(key, String(Date.now() + 3600000));

    // Act
    const tab = openTab([]);
    await flush();

    // Assert
    expect(FakeEventSource.instances).toHaveLength(1);
    expect(localStorage.getItem(key)).toBeNull();
    tab.stream.close();
  });

  describe('when the browser refuses to create a channel', () => {
    // BroadcastChannel exists, but its constructor throws where site data is blocked or the frame is sandboxed.
    class RefusedBroadcastChannel {
      constructor() {
        throw new DOMException('Blocked', 'SecurityError');
      }
    }

    beforeEach(() => {
      vi.stubGlobal('BroadcastChannel', RefusedBroadcastChannel);
    });

    it('given a refusal shared by this page, should report the wait from memory and storage', async () => {
      // Arrange
      const other = await otherPage();

      // Act
      expect(() => shareStreamRefusal(USER, Date.now() + REFUSAL_MS)).not.toThrow();

      // Assert: this page reads it, and so does another page, through storage
      expect(streamRefusalWait(USER)).toBeGreaterThan(0);
      expect(other.streamRefusalWait(USER)).toBeGreaterThan(0);
      other.resetStreamRefusals();
    });

    it('given no refusal, should open one EventSource for the tab', () => {
      // Act
      let stream: ReturnType<typeof openSharedStream> | undefined;
      expect(() => {
        stream = openSharedStream(STREAM_URL, USER);
      }).not.toThrow();

      // Assert
      expect(FakeEventSource.instances).toHaveLength(1);
      expect(FakeEventSource.instances[0].url).toBe(STREAM_URL);
      stream?.close();
    });

    it('given a pending refusal, should open no EventSource before the deadline', async () => {
      // Arrange
      shareStreamRefusal(USER, Date.now() + REFUSAL_MS);

      // Act
      const stream = openSharedStream(STREAM_URL, USER);
      await flush();

      // Assert
      expect(FakeEventSource.instances).toHaveLength(0);
      await new Promise(resolve => setTimeout(resolve, REFUSAL_MS + 100));
      expect(FakeEventSource.instances).toHaveLength(1);
      stream.close();
    });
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

  describe('when the account waits for a refusal deadline', () => {
    const tick = (ms: number) => vi.advanceTimersByTimeAsync(ms);
    const COOLDOWN_MS = 20000;

    beforeEach(() => {
      vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
    });

    it('given the leader and a follower reaching the deadline together, should open a single EventSource', async () => {
      // Arrange: the first tab leaves during the cooldown, after the two others started waiting
      shareStreamRefusal(USER, Date.now() + COOLDOWN_MS);
      const first = openTab([]);
      await tick(0);
      openTab(['open']);
      const follower = openTab(['open']);
      await tick(FOLLOWER_WAIT_MS + 1000);
      first.stream.close();
      await tick(0);

      // Act
      await tick(COOLDOWN_MS);
      FakeEventSource.instances[0]?.emit('open');
      await tick(FOLLOWER_WAIT_MS + 1000);

      // Assert
      expect(FakeEventSource.instances).toHaveLength(1);
      expect(follower.received.open).toHaveLength(1);
    });

    it('given a follower that no leader answers, should open its own EventSource after the deadline', async () => {
      // Arrange: another page holds the lock, and no tab answers on the channel
      vi.stubGlobal('navigator', { locks: { request: () => new Promise(() => {}) } });
      shareStreamRefusal(USER, Date.now() + COOLDOWN_MS);
      openTab(['open']);

      // Act
      await tick(COOLDOWN_MS + FOLLOWER_WAIT_MS + 100);

      // Assert
      expect(FakeEventSource.instances).toHaveLength(1);
    });

    it('given a follower joining less than the follower wait before the deadline, should wait that long past the deadline', async () => {
      // Arrange: another page holds the lock, and no tab answers on the channel
      vi.stubGlobal('navigator', { locks: { request: () => new Promise(() => {}) } });
      const joinBeforeDeadlineMs = 1000;
      shareStreamRefusal(USER, Date.now() + COOLDOWN_MS);
      await tick(COOLDOWN_MS - joinBeforeDeadlineMs);

      // Act
      openTab(['open']);
      await tick(joinBeforeDeadlineMs + FOLLOWER_WAIT_MS - 1);

      // Assert
      expect(FakeEventSource.instances).toHaveLength(0);
      await tick(1);
      expect(FakeEventSource.instances).toHaveLength(1);
    });

    it('given a waiting follower whose deadline moves later, should wait the follower wait past the new deadline', async () => {
      // Arrange: another page holds the lock, and no tab answers on the channel
      vi.stubGlobal('navigator', { locks: { request: () => new Promise(() => {}) } });
      const extensionMs = 2000;
      const firstDeadline = Date.now() + COOLDOWN_MS;
      shareStreamRefusal(USER, firstDeadline);
      openTab(['open']);
      await tick(1000);

      // Act
      shareStreamRefusal(USER, firstDeadline + extensionMs);
      await tick(firstDeadline + extensionMs + FOLLOWER_WAIT_MS - 1 - Date.now());

      // Assert
      expect(FakeEventSource.instances).toHaveLength(0);
      await tick(1);
      expect(FakeEventSource.instances).toHaveLength(1);
    });

    it('given a follower joining during the cooldown, should signal a pending connection from the start', async () => {
      // Arrange: another page holds the lock, and no tab answers on the channel
      vi.stubGlobal('navigator', { locks: { request: () => new Promise(() => {}) } });
      shareStreamRefusal(USER, Date.now() + COOLDOWN_MS);

      // Act
      const follower = openTab(['connecting']);
      await tick(FOLLOWER_WAIT_MS - 1);

      // Assert
      expect(follower.received.connecting).not.toHaveLength(0);
    });
  });

  describe('choosing how to share the stream', () => {
    it('given no Web Locks and a localStorage that refuses writes, should open a plain EventSource', () => {
      // Arrange
      vi.stubGlobal('navigator', {});
      const setItem = vi.spyOn(localStorage, 'setItem').mockImplementation(() => {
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

    it('given a plain stream and a deadline in storage, should open nothing before it and say it is refused', async () => {
      // Arrange
      vi.useFakeTimers();
      vi.stubGlobal('BroadcastChannel', undefined);
      shareStreamRefusal(USER, Date.now() + 20000);
      const refused = vi.fn();

      // Act
      const stream = openSharedStream(STREAM_URL, USER);
      stream.addEventListener('refused', refused);
      await vi.advanceTimersByTimeAsync(19000);
      const openedBefore = FakeEventSource.instances.length;
      await vi.advanceTimersByTimeAsync(1500);

      // Assert
      expect(openedBefore).toBe(0);
      expect(FakeEventSource.instances).toHaveLength(1);
      expect(refused).toHaveBeenCalledTimes(1);
      stream.close();
    });

    it('given a plain stream whose deadline is extended while it waits, should open nothing before the new one', async () => {
      // Arrange
      vi.useFakeTimers();
      vi.stubGlobal('BroadcastChannel', undefined);
      shareStreamRefusal(USER, Date.now() + 20000);
      const stream = openSharedStream(STREAM_URL, USER);
      await vi.advanceTimersByTimeAsync(10000);

      // Act: another tab of the account is refused, the deadline moves to 30 s from the start
      shareStreamRefusal(USER, Date.now() + 20000);
      await vi.advanceTimersByTimeAsync(19000);
      const openedBefore = FakeEventSource.instances.length;
      await vi.advanceTimersByTimeAsync(1500);

      // Assert
      expect(openedBefore).toBe(0);
      expect(FakeEventSource.instances).toHaveLength(1);
      stream.close();
    });

    it('given a plain stream closed while it waits for an extended deadline, should leave no timer', async () => {
      // Arrange
      vi.useFakeTimers();
      vi.stubGlobal('BroadcastChannel', undefined);
      shareStreamRefusal(USER, Date.now() + 20000);
      const stream = openSharedStream(STREAM_URL, USER);
      await vi.advanceTimersByTimeAsync(10000);
      shareStreamRefusal(USER, Date.now() + 20000);
      await vi.advanceTimersByTimeAsync(10500);

      // Act
      stream.close();

      // Assert
      expect(vi.getTimerCount()).toBe(0);
      await vi.advanceTimersByTimeAsync(20000);
      expect(FakeEventSource.instances).toHaveLength(0);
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
