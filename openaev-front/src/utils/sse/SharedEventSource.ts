type Listener = (event: MessageEvent) => void;

type ChannelMessage
  = | {
    kind: 'event';
    type: string;
    data: string;
  }
  | { kind: 'open' }
  | {
    kind: 'want';
    types: string[];
  }
  | { kind: 'roll-call' };

// Connection lifecycle types: each tab derives them locally, they are never relayed as stream events.
const LOCAL_ONLY_TYPES = new Set(['open', 'error']);

/**
 * One server-sent events connection per browser and stream URL, shared by every tab.
 *
 * Over HTTP/1.1 the browser allows 6 connections per host, and an EventSource holds one for as long
 * as the tab is open: with one stream per tab, the 6th tab has no connection left for its API calls
 * and hangs. Here a single tab, the leader, owns the EventSource and relays every event to the other
 * tabs through a BroadcastChannel.
 *
 * The leader is the tab holding a Web Lock named after the stream URL. Every other tab queues for
 * that lock, so when the leader closes its stream (last loader unmounted, tab closed or crashed),
 * the browser hands the lock to the next tab, which opens the EventSource and takes over.
 *
 * It exposes the subset of the EventSource API the data loader uses (addEventListener, onerror,
 * close), so it is a drop-in replacement. The URL carries the tenant, so tabs on different tenants
 * never share a stream.
 */
export class SharedEventSource {
  onerror: ((event: Event) => void) | null = null;

  private readonly url: string;

  private readonly channel: BroadcastChannel;

  private readonly listeners = new Map<string, Set<Listener>>();

  // Set only while this tab is the leader.
  private source: EventSource | undefined;

  // Types the leader listens to on its EventSource, so each is attached once.
  private readonly forwardedTypes = new Set<string>();

  private releaseLeadership: (() => void) | undefined;

  private readonly followerAbort = new AbortController();

  private closed = false;

  constructor(url: string) {
    this.url = url;
    const name = `openaev-stream:${url}`;
    this.channel = new BroadcastChannel(name);
    this.channel.onmessage = (event: MessageEvent<ChannelMessage>) => this.onChannelMessage(event.data);
    navigator.locks.request(name, { ifAvailable: true }, (lock) => {
      if (this.closed) return undefined;
      if (lock === null) {
        this.follow(name);
        return undefined;
      }
      return this.lead();
    });
  }

  addEventListener(type: string, listener: Listener): void {
    const set = this.listeners.get(type) ?? new Set<Listener>();
    set.add(listener);
    this.listeners.set(type, set);
    if (this.source !== undefined) {
      this.forward(type);
    } else if (!LOCAL_ONLY_TYPES.has(type)) {
      this.channel.postMessage({
        kind: 'want',
        types: [type],
      } satisfies ChannelMessage);
    }
  }

  close(): void {
    if (this.closed) return;
    this.closed = true;
    this.followerAbort.abort();
    this.source?.close();
    this.source = undefined;
    this.releaseLeadership?.();
    this.channel.close();
  }

  private follow(name: string): void {
    // A leader is already streaming, so this tab is live right away: the open event makes the data
    // loader fetch its initial data, as a fresh EventSource connection would.
    this.announceWantedTypes();
    this.dispatchLocal('open');
    navigator.locks
      .request(name, { signal: this.followerAbort.signal }, () => (this.closed ? undefined : this.lead()))
      // AbortError when this tab closes its stream while still queued for the lock.
      .catch(() => {});
  }

  // Resolves, releasing the lock, only when this tab closes its stream.
  private lead(): Promise<void> {
    return new Promise<void>((resolve) => {
      this.releaseLeadership = resolve;
      const source = new EventSource(this.url, { withCredentials: true });
      this.source = source;
      source.addEventListener('open', () => {
        // Followers reload too: they missed whatever happened while no tab was connected.
        this.channel.postMessage({ kind: 'open' } satisfies ChannelMessage);
        this.dispatchLocal('open');
      });
      source.onerror = event => this.onerror?.(event);
      [...this.listeners.keys()].forEach(type => this.forward(type));
      // The previous leader knew which types the followers listen to; this one has to ask again.
      this.channel.postMessage({ kind: 'roll-call' } satisfies ChannelMessage);
    });
  }

  private forward(type: string): void {
    if (this.source === undefined || LOCAL_ONLY_TYPES.has(type) || this.forwardedTypes.has(type)) return;
    this.forwardedTypes.add(type);
    this.source.addEventListener(type, (event) => {
      const { data } = event as MessageEvent<string>;
      this.channel.postMessage({
        kind: 'event',
        type,
        data,
      } satisfies ChannelMessage);
      this.dispatchLocal(type, data);
    });
  }

  private announceWantedTypes(): void {
    const types = [...this.listeners.keys()].filter(type => !LOCAL_ONLY_TYPES.has(type));
    if (types.length > 0) {
      this.channel.postMessage({
        kind: 'want',
        types,
      } satisfies ChannelMessage);
    }
  }

  private onChannelMessage(message: ChannelMessage): void {
    switch (message.kind) {
      case 'event':
        if (this.source === undefined) this.dispatchLocal(message.type, message.data);
        break;
      case 'open':
        if (this.source === undefined) this.dispatchLocal('open');
        break;
      case 'want':
        message.types.forEach(type => this.forward(type));
        break;
      case 'roll-call':
        if (this.source === undefined) this.announceWantedTypes();
        break;
      default:
        break;
    }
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
 * Opens the platform stream, shared across tabs where the browser supports it (BroadcastChannel and
 * Web Locks), or as a plain per-tab EventSource otherwise.
 */
export const openSharedStream = (url: string): EventSource | SharedEventSource => {
  if (typeof BroadcastChannel === 'undefined' || typeof navigator === 'undefined' || navigator.locks === undefined) {
    return new EventSource(url, { withCredentials: true });
  }
  return new SharedEventSource(url);
};
