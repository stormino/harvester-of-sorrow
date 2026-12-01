import { useQuery } from '@tanstack/react-query';
import { createContext, type ReactNode, useContext, useMemo } from 'react';
import { pollAfter, ratingKeys } from '../lib/ratings';
import { api } from './client';
import type { TitleRating } from './types';

type Map = Record<string, TitleRating>;

/** Rotten Tomatoes scores of these titles; titles never looked up fill in over the next seconds. */
export function useRatings(keys: (string | null | undefined)[]): Map {
  const titles = useMemo(() => ratingKeys(keys), [keys]);
  const q = useQuery({
    queryKey: ['ratings', titles.join(',')],
    queryFn: () => api.ratings(titles),
    enabled: titles.length > 0,
    staleTime: 10 * 60_000,
    retry: false,
    refetchInterval: (query) => pollAfter(query.state.data?.pending.length ?? 0, query.state.dataUpdateCount),
  });
  return q.data?.ratings ?? EMPTY;
}

const EMPTY: Map = {};
const Ctx = createContext<Map>(EMPTY);

/** Looks up the scores of a whole screen's titles in one request; cards read theirs with {@link useTitleRating}. */
export function RatingsProvider({ keys, children }: { keys: (string | null | undefined)[]; children: ReactNode }) {
  return <Ctx.Provider value={useRatings(keys)}>{children}</Ctx.Provider>;
}

export const useTitleRating = (key: string | null | undefined): TitleRating | undefined =>
  useContext(Ctx)[key ?? ''];
