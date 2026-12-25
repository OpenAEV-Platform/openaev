import { useEffect, useState } from 'react';

import { searchAssetGroupByIdAsOption } from '../../../../../../../../actions/asset_groups/assetgroup-action';
import { searchAssetsByIdAsOption } from '../../../../../../../../actions/assets/endpoint-actions';
import { searchTeamByIdAsOption } from '../../../../../../../../actions/teams/team-actions';
import { searchPlayerByIdAsOption } from '../../../../../../../../actions/users/User';
import { type Option } from '../../../../../../../../utils/Option';

// The ES inject expectation document only carries the target id (asset /
// asset group / team / player side): resolve the display name client-side so
// the Source column shows the actual target instead of a generic kind chip.

export type TargetKind = 'ASSETS' | 'ASSETS_GROUPS' | 'TEAMS' | 'PLAYERS';

type OptionsResponse = { data: Option[] };

const FETCHERS: Record<TargetKind, (ids: string[]) => Promise<OptionsResponse>> = {
  // Expectations can target any asset category, so resolve through the whole
  // asset inventory options, not the endpoint-only ones.
  ASSETS: searchAssetsByIdAsOption,
  ASSETS_GROUPS: searchAssetGroupByIdAsOption,
  TEAMS: searchTeamByIdAsOption,
  PLAYERS: ids => searchPlayerByIdAsOption(ids) as Promise<OptionsResponse>,
};

const cacheKey = (kind: TargetKind, id: string) => `${kind}:${id}`;

// id -> resolved label (null = unresolvable: deleted target or no read
// permission on the inventory). Cached for the whole session so paginating
// back and forth doesn't re-fetch.
const labelCache = new Map<string, string | null>();
const pendingBatches = new Map<TargetKind, Map<string, ((label: string | null) => void)[]>>();

const remember = (
  kind: TargetKind,
  batch: Map<string, ((label: string | null) => void)[]>,
  labelFor: (id: string) => string | null,
) => {
  batch.forEach((callbacks, id) => {
    const label = labelFor(id);
    labelCache.set(cacheKey(kind, id), label);
    callbacks.forEach(callback => callback(label));
  });
};

const flushBatch = (kind: TargetKind) => {
  const batch = pendingBatches.get(kind);
  if (!batch || batch.size === 0) return;
  pendingBatches.delete(kind);
  const ids = [...batch.keys()];
  // A thrown fetcher must settle too, or the chip stays aria-busy forever.
  let request: Promise<OptionsResponse>;
  try {
    request = Promise.resolve(FETCHERS[kind](ids));
  } catch {
    remember(kind, batch, () => null);
    return;
  }
  request
    .then((response) => {
      const byId = new Map(response.data.map(option => [option.id, option.label]));
      remember(kind, batch, id => byId.get(id) ?? null);
    })
    .catch(() => {
      // Cache the miss (e.g. restricted inventory) so the API isn't hammered;
      // callers fall back to the generic kind label.
      remember(kind, batch, () => null);
    });
};

const resolveTargetLabel = (kind: TargetKind, id: string): Promise<string | null> => {
  const key = cacheKey(kind, id);
  if (labelCache.has(key)) return Promise.resolve(labelCache.get(key) ?? null);
  return new Promise((resolve) => {
    let batch = pendingBatches.get(kind);
    if (!batch) {
      batch = new Map();
      pendingBatches.set(kind, batch);
      // All rows of a render pass share one API call per target kind.
      setTimeout(() => flushBatch(kind), 0);
    }
    const callbacks = batch.get(id);
    if (callbacks) {
      callbacks.push(resolve);
    } else {
      batch.set(id, [resolve]);
    }
  });
};

type Lookup = {
  key: string;
  label: string | null;
  pending: boolean;
};

// A cached hit or a cached miss is already settled. Only an id we have not
// looked up yet is pending, so a recycled row can go busy before paint.
const storedLookup = (key: string): Lookup => {
  if (key && labelCache.has(key)) {
    return {
      key,
      label: labelCache.get(key) ?? null,
      pending: false,
    };
  }
  return {
    key,
    label: null,
    pending: key !== '',
  };
};

export type InjectExpectationTargetLookup = {
  label: string | null;
  pending: boolean;
};

/** Label plus whether the shared batched lookup is still in flight. */
export const useInjectExpectationTargetLookup = (kind?: string, id?: string): InjectExpectationTargetLookup => {
  const validKind = (kind && kind in FETCHERS ? kind : undefined) as TargetKind | undefined;
  const requestKey = validKind && id ? cacheKey(validKind, id) : '';
  const [lookup, setLookup] = useState(() => storedLookup(requestKey));
  // Virtualized rows reuse one instance. Drop the previous target's label as
  // soon as the id changes, and don't report the new id as settled until its
  // own lookup finishes.
  if (lookup.key !== requestKey) {
    setLookup(storedLookup(requestKey));
  }
  useEffect(() => {
    if (!validKind || !id) return undefined;
    const key = cacheKey(validKind, id);
    let active = true;
    const publish = (resolved: string | null) => {
      if (!active) return;
      setLookup((current) => {
        if (current.key !== key) return current;
        if (current.label === resolved && !current.pending) return current;
        return {
          key,
          label: resolved,
          pending: false,
        };
      });
    };
    if (labelCache.has(key)) {
      publish(labelCache.get(key) ?? null);
      return undefined;
    }
    resolveTargetLabel(validKind, id).then((resolved) => {
      publish(resolved);
    });
    return () => {
      active = false;
    };
  }, [validKind, id]);
  const current = lookup.key === requestKey ? lookup : storedLookup(requestKey);
  return {
    label: current.label,
    pending: current.pending,
  };
};

/** Resolves the display name of an inject expectation target, or null while loading / unresolvable. */
const useInjectExpectationTargetLabel = (kind?: string, id?: string): string | null => {
  return useInjectExpectationTargetLookup(kind, id).label;
};

export default useInjectExpectationTargetLabel;
