import { type DependencyList, useEffect, useState } from 'react';

interface GroupMembers<T> {
  /** `null` until loaded, and after a failure. */
  members: T[] | null;
  failed: boolean;
}

/**
 * Members of a group, loaded again each time `deps` change. A `null` loader loads nothing and keeps
 * the last result.
 */
const useGroupMembers = <T>(load: (() => Promise<T[]>) | null, deps: DependencyList): GroupMembers<T> => {
  const [state, setState] = useState<GroupMembers<T>>({
    members: null,
    failed: false,
  });
  useEffect(() => {
    if (!load) return undefined;
    // The answer of an earlier load must not stand for the current members.
    let superseded = false;
    setState({
      members: null,
      failed: false,
    });
    load()
      .then((members) => {
        if (!superseded) {
          setState({
            members,
            failed: false,
          });
        }
      })
      // Already notified by the call.
      .catch(() => {
        if (!superseded) {
          setState({
            members: null,
            failed: true,
          });
        }
      });
    return () => {
      superseded = true;
    };
  }, deps);
  return state;
};

export default useGroupMembers;
