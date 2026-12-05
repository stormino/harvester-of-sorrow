import { useQuery } from '@tanstack/react-query';
import { type ReactNode, useMemo } from 'react';
import { useNavigate } from 'react-router';
import { api } from '../api/client';
import type { WatchlistItem } from '../api/types';
import { groupFromItem } from '../lib/watchlist';
import { TitlePanel } from './TitlePanel';

/**
 * The title panel for a title known by name only (saved to the watchlist, suggested): a fresh
 * search by title finds where it can be downloaded now, the same way as on the search page.
 */
export function LookupPanel({ item, onClose, extraActions, xdcc: xdccMode = 'auto' }: {
  item: WatchlistItem; onClose: () => void; extraActions?: ReactNode;
  /** 'auto' looks XDCC up straight away; 'on-demand' offers a button to the search page instead. */
  xdcc?: 'auto' | 'on-demand';
}) {
  const streams = useQuery({
    queryKey: ['search', item.title, 'BOTH'],
    queryFn: () => api.search(item.title, 'BOTH'),
    staleTime: 5 * 60_000,
    retry: false,
  });
  const xdccStatus = useQuery({ queryKey: ['xdcc-status'], queryFn: api.xdccStatus, staleTime: 60_000, enabled: xdccMode === 'auto' });
  const navigate = useNavigate();
  const onDemand = xdccMode === 'on-demand';
  const xdccEnabled = !onDemand && item.title.trim().length >= 3 && !!xdccStatus.data?.available;
  const xdcc = useQuery({
    queryKey: ['xdcc-search', item.title],
    queryFn: () => api.xdccSearch(item.title),
    enabled: xdccEnabled,
    staleTime: 5 * 60_000,
    retry: false,
  });
  const group = useMemo(() => groupFromItem(item, xdcc.data?.titles, streams.data),
    [item, xdcc.data, streams.data]);
  const loading = !onDemand && (xdccStatus.isLoading || (xdccEnabled && xdcc.isLoading));

  return <TitlePanel group={group} onClose={onClose} xdccLoading={loading}
    extraActions={extraActions} sourcesLoading={streams.isLoading}
    // XDCC isn't always searched here: saving lets the server look the title up everywhere
    availabilityKnown={!onDemand && !loading && !streams.isLoading}
    onSearchXdcc={onDemand ? () => navigate(`/?q=${encodeURIComponent(item.title)}`) : undefined} />;
}
