import { onStreamRefusal, streamRefusalWait } from './streamRefusalDeadline';

type Listener = (event: MessageEvent) => void;

type ChannelMessage
  = | {
    kind: 'event';
    type: string;
    data: string;
  }
  // Leader → followers: its EventSource opened (or reopened), so every tab reloads its data.
  | { kind: 'open' }
  // Leader → followers: its EventSource failed, so every tab backs off and reconnects.
  | { kind: 'error' }
  // Leader → followers, in answer to a hello: its EventSource is open and receiving.
  | { kind: 'live' }
  // Leader → followers, every second while its EventSource connects: wait for it.
  | { kind: 'connecting' }
  // Follower → leader: this tab just joined and listens to these types.
  | {
    kind: 'hello';
    types: string[];
  }
  | {
    kind: 'want';
    types: string[];
  }
  // New leader → followers: tell me which types you listen to.
  | { kind: 'roll-call' };

// Connection lifecycle types: each tab derives them locally, they are never relayed as stream events.
// 'connecting' tells the tab a connection attempt started, so its ping watchdog gives it time to open.
// 'refused' tells the tab the platform refused the stream of the account, so it loads without one.
const LOCAL_ONLY_TYPES = new Set(['open', 'error', 'connecting', 'refused']);

const CONNECTING_SIGNAL_MS = 1000;

/**
 * How long the leader keeps telling the followers to wait while its EventSource connects. A request
 * that stays pending longer (a hidden leader, whose watchdog does not run) must not keep the other
 * tabs waiting for good: once the signal stops, they open their own stream.
 */
export const CONNECTING_SIGNAL_MAX_MS = 10000;

// The server pings every second: a leader that received nothing for this long holds a dead connection.
const STALE_AFTER_MS = 5000;

/**
 * How long a joining tab waits for the leader to confirm its stream before opening its own.
 *
 * A leader that holds the lock but runs no code (tab frozen by the browser) never answers. Without
 * this the follower would wait for it forever, and a tab only loads its data once its stream opens.
 * Kept under the data loader's ping watchdog (5 s), which would otherwise recycle the follower first.
 */
export const FOLLOWER_WAIT_MS = 3000;

// How often a tab on its own stream asks again for a leader, to go back to a single shared connection.
export const REJOIN_EVERY_MS = 30000;

/** The subset of the EventSource API the data loader uses. */
export interface StreamConnection {
  onerror: ((event: Event) => void) | null;
  addEventListener(type: string, listener: Listener): void;
  close(): void;
  /** False for a tab that follows the stream of another tab. A plain EventSource has no such method. */
  isLeader?(): boolean;
}

/** Leadership of one stream among the tabs of a browser: at most one tab leads at a time. */
interface Election {
  /**
   * Queues this tab for the leadership. `lead` runs once it is granted, and the leadership lasts until
   * the promise `lead` returns resolves. `lost` aborts if the leadership is taken away meanwhile.
   */
  start(lead: (lost: AbortSignal) => Promise<void>): Promise<void>;
  /** Called on stream activity, so a lease never lapses while the leader's stream is live. */
  renew(): void;
  /** Leaves the queue. A granted leadership ends when the promise returned by `lead` resolves. */
  cancel(): void;
}

/** Web Locks: the browser grants the lock to one tab and hands it to the next one when released. */
class WebLockElection implements Election {
  private readonly name: string;

  private readonly abort = new AbortController();

  constructor(name: string) {
    this.name = name;
  }

  async start(lead: (lost: AbortSignal) => Promise<void>): Promise<void> {
    // A lock is never taken away from its holder.
    const neverLost = new AbortController().signal;
    await navigator.locks.request(this.name, { signal: this.abort.signal }, () => lead(neverLost));
  }

  renew(): void {
    // Nothing to renew: the lock is held until released.
  }

  cancel(): void {
    this.abort.abort();
  }
}

const LEASE_MS = 5000;
const LEASE_RENEW_MS = 1000;
const LEASE_CONFIRM_MS = 100;

interface Lease {
  owner: string;
  expires: number;
}

/**
 * Fallback for insecure contexts (plain HTTP), where Web Locks do not exist: a lease in localStorage.
 *
 * The leader renews it every second, on its stream events and on a timer; the other tabs poll it and
 * claim it once it is released or has expired (leader tab closed or crashed). Two tabs claiming at
 * once both write, the last write wins, and the other one sees it when it reads the lease back. A
 * leader whose lease lapsed (its timers were throttled while hidden) sees another owner on its next
 * renewal and steps down.
 */
class LeaseElection implements Election {
  private readonly key: string;

  private readonly id = `${Date.now()}-${Math.random().toString(36).slice(2)}`;

  private state: 'idle' | 'waiting' | 'claiming' | 'leading' | 'done' = 'idle';

  private pollTimer: ReturnType<typeof setTimeout> | undefined;

  private renewTimer: ReturnType<typeof setInterval> | undefined;

  private lastRenewAt = 0;

  private lost: AbortController | undefined;

  private lead: ((lost: AbortSignal) => Promise<void>) | undefined;

  private resolveStart: (() => void) | undefined;

  private readonly onStorage = (event: StorageEvent) => {
    // Released by the leader: claim it now rather than on the next poll.
    if (event.key === this.key && event.newValue === null) this.tryClaim();
  };

  constructor(name: string) {
    this.key = name;
  }

  start(lead: (lost: AbortSignal) => Promise<void>): Promise<void> {
    this.lead = lead;
    this.state = 'waiting';
    window.addEventListener('storage', this.onStorage);
    return new Promise<void>((resolve) => {
      this.resolveStart = resolve;
      this.tryClaim();
    });
  }

  renew(force = false): void {
    if (this.state !== 'leading') return;
    const now = Date.now();
    if (!force && now - this.lastRenewAt < LEASE_RENEW_MS) return;
    if (this.read()?.owner !== this.id) {
      this.lost?.abort();
      return;
    }
    this.write(now);
  }

  cancel(): void {
    if (this.state === 'waiting' || this.state === 'claiming' || this.state === 'idle') this.finish();
  }

  private tryClaim(): void {
    if (this.state !== 'waiting') return;
    clearTimeout(this.pollTimer);
    const lease = this.read();
    if (lease !== null && lease.owner !== this.id && lease.expires > Date.now()) {
      this.pollTimer = setTimeout(() => this.tryClaim(), LEASE_RENEW_MS);
      return;
    }
    this.write(Date.now());
    this.state = 'claiming';
    this.pollTimer = setTimeout(() => this.confirm(), LEASE_CONFIRM_MS);
  }

  private confirm(): void {
    if (this.state !== 'claiming') return;
    if (this.read()?.owner !== this.id) {
      this.state = 'waiting';
      this.tryClaim();
      return;
    }
    this.state = 'leading';
    const lost = new AbortController();
    this.lost = lost;
    this.renewTimer = setInterval(() => this.renew(true), LEASE_RENEW_MS);
    (this.lead?.(lost.signal) ?? Promise.resolve()).finally(() => {
      clearInterval(this.renewTimer);
      this.renewTimer = undefined;
      if (lost.signal.aborted && this.resolveStart !== undefined) {
        // Taken over by another tab while this one still wants to stream: queue again.
        this.state = 'waiting';
        this.tryClaim();
        return;
      }
      this.finish();
    });
  }

  private finish(): void {
    clearTimeout(this.pollTimer);
    clearInterval(this.renewTimer);
    window.removeEventListener('storage', this.onStorage);
    if (this.read()?.owner === this.id) this.remove();
    this.state = 'done';
    const resolve = this.resolveStart;
    this.resolveStart = undefined;
    resolve?.();
  }

  private read(): Lease | null {
    try {
      const raw = localStorage.getItem(this.key);
      return raw === null ? null : (JSON.parse(raw) as Lease);
    } catch {
      return null;
    }
  }

  private write(now: number): void {
    this.lastRenewAt = now;
    try {
      localStorage.setItem(this.key, JSON.stringify({
        owner: this.id,
        expires: now + LEASE_MS,
      } satisfies Lease));
    } catch {
      // Storage full or blocked: the lease lapses and another tab takes over.
    }
  }

  private remove(): void {
    try {
      localStorage.removeItem(this.key);
    } catch {
      // Blocked storage: the lease expires on its own.
    }
  }
}

// The lease needs writes: a localStorage that exists but refuses them (quota, blocked site data) would
// leave every tab claiming the lease in a loop, so the election is used only when a write goes through.
const isLocalStorageUsable = (): boolean => {
  try {
    if (typeof window === 'undefined' || typeof localStorage === 'undefined' || localStorage === null) return false;
    const probe = 'openaev-stream:probe';
    localStorage.setItem(probe, '1');
    localStorage.removeItem(probe);
    return true;
  } catch {
    // Accessing or writing localStorage throws where site data is blocked or the quota is full.
    return false;
  }
};

const hasWebLocks = (): boolean => typeof navigator !== 'undefined' && navigator.locks !== undefined;

// BroadcastChannel can exist and refuse to be created (SecurityError where site data is blocked or the
// frame is sandboxed): the stream is shared only when a channel opens.
const isBroadcastChannelUsable = (): boolean => {
  if (typeof BroadcastChannel === 'undefined') return false;
  try {
    new BroadcastChannel('openaev-stream:probe').close();
    return true;
  } catch {
    return false;
  }
};

/**
 * One server-sent events connection per browser, user and stream URL, shared by every tab.
 *
 * Over HTTP/1.1 the browser allows 6 connections per host, and an EventSource holds one for as long
 * as the tab is open: with one stream per tab, the 6th tab has no connection left for its API calls
 * and hangs. Here a single tab, the leader, owns the EventSource and relays every event to the other
 * tabs through a BroadcastChannel.
 *
 * The leader is elected with a Web Lock, or with a localStorage lease where Web Locks do not exist
 * (plain HTTP). Every other tab queues for the leadership, so when the leader closes its stream (last
 * loader unmounted, tab closed or crashed), the next tab opens the EventSource and takes over.
 *
 * A follower never assumes the leader's stream is up: it gets an open event only when the leader
 * confirms its stream is live or reopens it, and an error event when the leader's stream fails, so
 * the data loader's reload and backoff behave as with a per-tab EventSource. A leader holding a
 * stream that went silent (half-open connection) reopens it when a tab joins.
 *
 * The stream is scoped by user as well as by URL (which carries the tenant): the server authorizes
 * each event for the user who opened the stream, so tabs of different users never share one.
 */
export class SharedEventSource implements StreamConnection {
  onerror: ((event: Event) => void) | null = null;

  private readonly url: string;

  private readonly channel: BroadcastChannel;

  private readonly election: Election;

  private readonly listeners = new Map<string, Set<Listener>>();

  // Set only while this tab is the leader.
  private source: EventSource | undefined;

  // Types the leader listens to on its EventSource, so each is attached once.
  private readonly forwardedTypes = new Set<string>();

  private releaseLeadership: (() => void) | undefined;

  // Leader: last time its EventSource delivered anything.
  private lastEventAt = 0;

  // Follower: whether the leader's stream is known to be live, so joining it reloads only once.
  private live = false;

  // Follower whose leader did not answer in time: its own EventSource, dropped once a leader shows up.
  private ownSource: EventSource | undefined;

  // Types listened to on ownSource, so each is attached once, like forwardedTypes for the leader.
  private readonly ownTypes = new Set<string>();

  private waitTimer: ReturnType<typeof setTimeout> | undefined;

  // While the tab waits for the refusal deadline: tells the data loader's watchdog, as PlainStream does,
  // that a connection attempt is pending.
  private cooldownTicker: ReturnType<typeof setInterval> | undefined;

  private rejoinTimer: ReturnType<typeof setInterval> | undefined;

  // Leader: signals the followers while its EventSource connects.
  private connectingTimer: ReturnType<typeof setInterval> | undefined;

  private closed = false;

  private readonly scope: string;

  // The tab leads but waits for the refusal deadline of the account before it opens the stream.
  private deferTimer: ReturnType<typeof setTimeout> | undefined;

  private readonly stopListeningToRefusals: () => void;

  constructor(url: string, scope: string) {
    this.url = url;
    this.scope = scope;
    const name = `openaev-stream:${scope}:${url}`;
    this.channel = new BroadcastChannel(name);
    this.channel.onmessage = (event: MessageEvent<ChannelMessage>) => this.onChannelMessage(event.data);
    this.election = hasWebLocks() ? new WebLockElection(name) : new LeaseElection(name);
    // Until it leads, this tab follows: a live leader answers so this tab loads its data.
    this.post({
      kind: 'hello',
      types: [],
    });
    this.waitForLeader();
    // A refusal shared by any tab of the account (or one that runs) tells this tab to load what it
    // can without a stream: it will not open one before the deadline.
    this.stopListeningToRefusals = onStreamRefusal(scope, () => this.onRefusal());
    if (streamRefusalWait(scope) > 0) queueMicrotask(() => this.dispatchRefused());
    this.election.start(lost => this.lead(lost)).catch(() => {
      // AbortError when this tab closes its stream while still queued. Any other failure (document
      // no longer active) is reported like a broken connection, so the data loader retries.
      if (!this.closed) this.onerror?.(new Event('error'));
    });
  }

  addEventListener(type: string, listener: Listener): void {
    const set = this.listeners.get(type) ?? new Set<Listener>();
    set.add(listener);
    this.listeners.set(type, set);
    if (this.source !== undefined) {
      this.forward(type);
    } else if (!LOCAL_ONLY_TYPES.has(type)) {
      this.listenOwn(type);
      this.post({
        kind: 'want',
        types: [type],
      });
    }
  }

  isLeader(): boolean {
    return this.source !== undefined || this.ownSource !== undefined;
  }

  close(): void {
    if (this.closed) return;
    this.closed = true;
    this.stopWaiting();
    this.stopConnectingSignal();
    clearTimeout(this.deferTimer);
    this.deferTimer = undefined;
    this.stopListeningToRefusals();
    this.dropOwnSource();
    this.election.cancel();
    this.source?.close();
    this.source = undefined;
    this.releaseLeadership?.();
    this.releaseLeadership = undefined;
    this.channel.close();
  }

  // Resolves, releasing the leadership, when this tab closes its stream or loses the leadership.
  private lead(lost: AbortSignal): Promise<void> {
    if (this.closed) return Promise.resolve();
    return new Promise<void>((resolve) => {
      this.releaseLeadership = resolve;
      lost.addEventListener('abort', () => this.stepDown());
      this.connect();
    });
  }

  private dispatchRefused(): void {
    if (!this.closed) this.dispatchLocal('refused');
  }

  // A later deadline moves the wait of a tab waiting for a leader: the leader gets FOLLOWER_WAIT_MS
  // from the new deadline.
  private onRefusal(): void {
    if (this.waitTimer !== undefined) this.waitForLeader();
    this.dispatchRefused();
  }

  // Milliseconds this account waits after a refusal, shared by every tab.
  private refusalWait(): number {
    return streamRefusalWait(this.scope);
  }

  private connect(): boolean {
    const wait = this.refusalWait();
    if (wait > 0) {
      // Leading, but no stream before the deadline every tab of the account shares.
      this.stopWaiting();
      clearTimeout(this.deferTimer);
      this.deferTimer = setTimeout(() => {
        this.deferTimer = undefined;
        if (!this.closed && this.releaseLeadership !== undefined) this.connect();
      }, wait);
      this.signalCooldown();
      return true;
    }
    // Leading now: the stream this tab may have opened on its own makes way for the shared one.
    this.stopWaiting();
    this.dropOwnSource();
    this.forwardedTypes.clear();
    let source: EventSource;
    try {
      source = new EventSource(this.url, { withCredentials: true });
    } catch {
      this.releaseLeadership?.();
      this.releaseLeadership = undefined;
      this.post({ kind: 'error' });
      queueMicrotask(() => {
        if (!this.closed) this.onerror?.(new Event('error'));
      });
      return false;
    }
    this.source = source;
    this.lastEventAt = Date.now();
    this.dispatchLocal('connecting');
    this.signalConnecting();
    source.addEventListener('open', () => {
      this.stopConnectingSignal();
      this.touch();
      // Followers reload too: they missed whatever happened while no tab was connected.
      this.post({ kind: 'open' });
      this.dispatchLocal('open');
    });
    // Tracks the server pings even when no tab listens to them, to detect a silent connection.
    source.addEventListener('ping', () => this.touch());
    source.onerror = (event) => {
      this.stopConnectingSignal();
      this.post({ kind: 'error' });
      this.onerror?.(event);
    };
    [...this.listeners.keys()].forEach(type => this.forward(type));
    // A new stream forwards only this tab's types until the followers tell it theirs again.
    this.post({ kind: 'roll-call' });
    return true;
  }

  // Lease taken over by another tab: stop streaming and follow the new leader.
  private stepDown(): void {
    this.stopWaiting();
    this.stopConnectingSignal();
    this.source?.close();
    this.source = undefined;
    this.forwardedTypes.clear();
    this.live = false;
    this.releaseLeadership?.();
    this.releaseLeadership = undefined;
    this.post({
      kind: 'hello',
      types: this.wantedTypes(),
    });
  }

  private signalConnecting(): void {
    this.stopConnectingSignal();
    const startedAt = Date.now();
    this.post({ kind: 'connecting' });
    this.connectingTimer = setInterval(() => {
      if (Date.now() - startedAt >= CONNECTING_SIGNAL_MAX_MS) {
        this.stopConnectingSignal();
        return;
      }
      this.post({ kind: 'connecting' });
    }, CONNECTING_SIGNAL_MS);
  }

  private stopConnectingSignal(): void {
    clearInterval(this.connectingTimer);
    this.connectingTimer = undefined;
  }

  private signalCooldown(): void {
    clearInterval(this.cooldownTicker);
    this.cooldownTicker = setInterval(() => this.dispatchLocal('connecting'), CONNECTING_SIGNAL_MS);
  }

  /**
   * Waits for a leader to confirm its stream before this tab opens its own. The leader opens at the
   * refusal deadline of the account, or now when there is none, and gets FOLLOWER_WAIT_MS from that
   * moment to announce it. Until the deadline the tab tells the data loader's watchdog that a
   * connection attempt is pending.
   */
  private waitForLeader(): void {
    this.stopWaiting();
    const wait = this.refusalWait();
    this.waitTimer = setTimeout(() => this.streamAlone(), wait + FOLLOWER_WAIT_MS);
    if (wait > 0) this.signalCooldown();
  }

  private stopWaiting(): void {
    clearTimeout(this.waitTimer);
    this.waitTimer = undefined;
    clearInterval(this.cooldownTicker);
    this.cooldownTicker = undefined;
  }

  /**
   * No leader confirmed its stream in time: open one for this tab only, as before the shared stream,
   * so the tab never hangs on its loader. It stays queued for the leadership and goes back to
   * following as soon as a leader announces its stream.
   */
  private streamAlone(): void {
    this.stopWaiting();
    if (this.closed || this.source !== undefined || this.live || this.ownSource !== undefined) return;
    if (this.refusalWait() > 0) {
      this.waitForLeader();
      return;
    }
    let source: EventSource;
    try {
      source = new EventSource(this.url, { withCredentials: true });
    } catch {
      this.onerror?.(new Event('error'));
      return;
    }
    this.ownSource = source;
    this.dispatchLocal('connecting');
    source.addEventListener('open', () => this.dispatchLocal('open'));
    source.onerror = event => this.onerror?.(event);
    this.wantedTypes().forEach(type => this.listenOwn(type));
    // A live leader answers a hello, and its answer makes this tab follow it again.
    this.rejoinTimer = setInterval(() => this.post({
      kind: 'hello',
      types: this.wantedTypes(),
    }), REJOIN_EVERY_MS);
  }

  private listenOwn(type: string): void {
    const source = this.ownSource;
    if (source === undefined || this.ownTypes.has(type)) return;
    this.ownTypes.add(type);
    source.addEventListener(type, (event) => {
      // Ignore a source already dropped: a listener can still be queued when it closes.
      if (this.ownSource === source) this.dispatchLocal(type, (event as MessageEvent<string>).data);
    });
  }

  private dropOwnSource(): void {
    clearInterval(this.rejoinTimer);
    this.rejoinTimer = undefined;
    this.ownSource?.close();
    this.ownSource = undefined;
    this.ownTypes.clear();
  }

  private touch(): void {
    this.lastEventAt = Date.now();
    this.election.renew();
  }

  private forward(type: string): void {
    if (this.source === undefined || LOCAL_ONLY_TYPES.has(type) || this.forwardedTypes.has(type)) return;
    this.forwardedTypes.add(type);
    this.source.addEventListener(type, (event) => {
      this.touch();
      const { data } = event as MessageEvent<string>;
      this.post({
        kind: 'event',
        type,
        data,
      });
      this.dispatchLocal(type, data);
    });
  }

  private welcome(): void {
    if (this.source === undefined || this.source.readyState !== EventSource.OPEN) {
      // Still connecting: its open event will reach the newcomer.
      return;
    }
    if (Date.now() - this.lastEventAt > STALE_AFTER_MS) {
      // No ping for a while: the connection died without an error. Reopen it; its open event makes
      // every tab reload.
      this.stopConnectingSignal();
      this.source.close();
      this.connect();
      return;
    }
    this.post({ kind: 'live' });
  }

  // A leader's stream is live: follow it, dropping this tab's own stream if it had to open one.
  private follow(): void {
    this.stopWaiting();
    const hadOwnSource = this.ownSource !== undefined;
    this.dropOwnSource();
    if (hadOwnSource) {
      // The leader does not know the types this tab listens to yet.
      const types = this.wantedTypes();
      if (types.length > 0) {
        this.post({
          kind: 'want',
          types,
        });
      }
    }
    this.live = true;
    this.dispatchLocal('open');
  }

  private wantedTypes(): string[] {
    return [...this.listeners.keys()].filter(type => !LOCAL_ONLY_TYPES.has(type));
  }

  private onChannelMessage(message: ChannelMessage): void {
    const leading = this.source !== undefined;
    switch (message.kind) {
      case 'event':
        // A tab on its own stream already gets every event from it.
        if (!leading && this.ownSource === undefined) this.dispatchLocal(message.type, message.data);
        break;
      case 'open':
        if (!leading) this.follow();
        break;
      case 'live':
        if (!leading && !this.live) this.follow();
        break;
      case 'connecting':
        if (leading || this.ownSource !== undefined) break;
        // The leader is alive and its stream is coming: keep waiting for it, and keep the watchdog quiet.
        if (!this.live) this.waitForLeader();
        this.dispatchLocal('connecting');
        break;
      case 'error':
        // A tab on its own stream does not depend on the leader's.
        if (!leading && this.ownSource === undefined) {
          this.live = false;
          this.onerror?.(new Event('error'));
        }
        break;
      case 'hello':
        message.types.forEach(type => this.forward(type));
        if (leading) this.welcome();
        break;
      case 'want':
        message.types.forEach(type => this.forward(type));
        break;
      case 'roll-call':
        if (!leading) {
          const types = this.wantedTypes();
          if (types.length > 0) {
            this.post({
              kind: 'want',
              types,
            });
          }
        }
        break;
      default:
        break;
    }
  }

  private post(message: ChannelMessage): void {
    this.channel.postMessage(message);
  }

  private dispatchLocal(type: string, data?: string): void {
    const event = new MessageEvent(type, { data });
    this.listeners.get(type)?.forEach((listener) => {
      try {
        listener(event);
      } catch (error) {
        // Like a native EventSource: a throwing listener is reported but never stops the others.
        setTimeout(() => {
          throw error;
        });
      }
    });
  }
}

/**
 * A per-tab EventSource for a browser that cannot share one. It reads the same refusal deadline as the
 * shared stream: it opens none before it, and it tells the data loader ('refused') that the platform
 * refuses the stream, so the screens load without one.
 */
class PlainStream implements StreamConnection {
  onerror: ((event: Event) => void) | null = null;

  private readonly listeners = new Map<string, Set<Listener>>();

  private source: EventSource | undefined;

  private timer: ReturnType<typeof setTimeout> | undefined;

  // Tells the data loader's watchdog that a connection attempt is pending while the tab waits.
  private ticker: ReturnType<typeof setInterval> | undefined;

  private closed = false;

  private readonly stopListeningToRefusals: () => void;

  constructor(private readonly url: string, private readonly scope: string) {
    this.stopListeningToRefusals = onStreamRefusal(scope, () => this.dispatchRefused());
    const wait = streamRefusalWait(scope);
    if (wait > 0) {
      queueMicrotask(() => this.dispatchRefused());
      this.openAfter(wait);
      this.ticker = setInterval(() => this.dispatch('connecting'), CONNECTING_SIGNAL_MS);
    } else {
      this.open();
    }
  }

  addEventListener(type: string, listener: Listener): void {
    const set = this.listeners.get(type) ?? new Set<Listener>();
    set.add(listener);
    this.listeners.set(type, set);
    if (!LOCAL_ONLY_TYPES.has(type) || type === 'open' || type === 'error') this.source?.addEventListener(type, listener);
  }

  close(): void {
    if (this.closed) return;
    this.closed = true;
    clearTimeout(this.timer);
    clearInterval(this.ticker);
    this.stopListeningToRefusals();
    this.source?.close();
    this.source = undefined;
  }

  // Another tab can move the deadline while this one waits: it is read again when the wait ends.
  private openAfter(wait: number): void {
    this.timer = setTimeout(() => {
      const left = streamRefusalWait(this.scope);
      if (left > 0) {
        this.openAfter(left);
      } else {
        this.open();
      }
    }, wait);
  }

  private open(): void {
    clearInterval(this.ticker);
    if (this.closed) return;
    const source = new EventSource(this.url, { withCredentials: true });
    this.source = source;
    source.onerror = event => this.onerror?.(event);
    this.listeners.forEach((set, type) => {
      if (!LOCAL_ONLY_TYPES.has(type) || type === 'open' || type === 'error') set.forEach(listener => source.addEventListener(type, listener));
    });
  }

  private dispatch(type: string): void {
    if (this.closed) return;
    this.listeners.get(type)?.forEach(listener => listener(new MessageEvent(type)));
  }

  private dispatchRefused(): void {
    this.dispatch('refused');
  }
}

/**
 * Opens the platform stream, shared across the tabs of a browser where it supports it
 * (BroadcastChannel, and Web Locks or localStorage), or as a plain per-tab EventSource otherwise.
 * `scope` identifies the user: tabs of different users never share a stream.
 */
export const openSharedStream = (url: string, scope: string): StreamConnection => {
  if (!isBroadcastChannelUsable() || (!hasWebLocks() && !isLocalStorageUsable())) {
    // No deadline: a native EventSource, as before. During a cooldown, one that waits for it.
    return streamRefusalWait(scope) > 0
      ? new PlainStream(url, scope)
      : new EventSource(url, { withCredentials: true });
  }
  return new SharedEventSource(url, scope);
};
