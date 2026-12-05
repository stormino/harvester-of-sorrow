import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useMemo } from 'react';
import { api } from '../api/client';
import type { WatchlistItem, WatchlistRequest } from '../api/types';
import { useToast } from '../components/Toast';
import type { TitleGroup } from './titles';
import { isPending, placeholderItem, requestFromGroup, requestFromItem } from './watchlist';

export const WATCHLIST_KEY = ['watchlist'] as const;

/** The user's watchlist and actions on it; every change shows a toast with Undo. */
export function useWatchlist() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const list = useQuery({
    queryKey: WATCHLIST_KEY, queryFn: api.watchlist, staleTime: 60_000,
    // A title saved without knowing where it is gets looked up by the server: follow it until done
    refetchInterval: (q) => (q.state.data?.some((i) => i.checking) ? 4000 : false),
  });
  const byKey = useMemo(() => new Map((list.data ?? []).map((i) => [i.titleKey, i])), [list.data]);

  const setList = (f: (xs: WatchlistItem[]) => WatchlistItem[]) =>
    qc.setQueryData<WatchlistItem[]>(WATCHLIST_KEY, (xs) => f(xs ?? []));

  const add = async (req: WatchlistRequest, announce: boolean) => {
    // The bookmark turns on now; the server's copy replaces the placeholder when it is back
    const placeholder = placeholderItem(req);
    setList((xs) => [placeholder, ...xs.filter((x) => x.titleKey !== req.titleKey)]);
    try {
      const item = await api.addToWatchlist(req);
      setList((xs) => [item, ...xs.filter((x) => x.id !== item.id && x.id !== placeholder.id)]);
      if (announce) {
        toast(`${item.title} saved to your watchlist`, 'success',
          { action: { label: 'Undo', onClick: () => void remove(item, false) } });
      }
    } catch (e) {
      setList((xs) => xs.filter((x) => x.id !== placeholder.id));
      toast(`Could not save ${req.title}: ${(e as Error).message}`, 'error');
    }
  };

  const remove = async (item: WatchlistItem, announce: boolean) => {
    setList((xs) => xs.filter((x) => x.id !== item.id));
    try {
      await api.removeFromWatchlist(item.id);
      if (announce) {
        toast(`${item.title} removed from your watchlist`, 'contrast',
          { action: { label: 'Undo', onClick: () => void add(requestFromItem(item), false) } });
      }
    } catch (e) {
      void qc.invalidateQueries({ queryKey: WATCHLIST_KEY });
      toast(`Could not remove ${item.title}: ${(e as Error).message}`, 'error');
    }
  };

  return {
    items: list.data ?? [],
    /** Titles that became available since the user last opened them. */
    newCount: (list.data ?? []).filter((i) => i.newlyAvailable).length,
    isLoading: list.isLoading,
    error: list.error as Error | null,
    saved: (key: string) => byKey.get(key),
    /**
     * Saves a search result, or removes it when it is already saved. {@code known}: false when the group may not
     * list every source (a For you title); the server then looks it up.
     */
    toggle: async (g: TitleGroup, known = true) => {
      const existing = byKey.get(g.key);
      if (existing && isPending(existing)) return; // still being saved
      return existing ? remove(existing, true) : add(requestFromGroup(g, known), true);
    },
    remove: (item: WatchlistItem) => remove(item, true),
    /** The user opened a title that became available: its badge goes (errors ignored). */
    markSeen: async (item: WatchlistItem) => {
      if (!item.newlyAvailable) return;
      setList((xs) => xs.map((x) => (x.id === item.id ? { ...x, newlyAvailable: false } : x)));
      try {
        await api.markWatchlistSeen(item.id);
      } catch {
        // shown again on the next load
      }
    },
    /** Runs the daily check now for this user's waiting titles. */
    check: async () => {
      try {
        const items = await api.checkWatchlist();
        qc.setQueryData<WatchlistItem[]>(WATCHLIST_KEY, items);
        const found = items.filter((i) => i.newlyAvailable).length;
        toast(found ? `${found} title${found > 1 ? 's' : ''} can now be downloaded` : 'Nothing new yet: checked again tomorrow',
          found ? 'success' : 'contrast');
      } catch (e) {
        toast(`Could not check the watchlist: ${(e as Error).message}`, 'error');
      }
    },
    /** Quietly stores what a fresh look at a saved title found (no toast, errors ignored). */
    refresh: async (g: TitleGroup) => {
      try {
        const item = await api.addToWatchlist(requestFromGroup(g));
        setList((xs) => xs.map((x) => (x.id === item.id ? item : x)));
      } catch {
        // the saved entry stays as it was
      }
    },
  };
}
