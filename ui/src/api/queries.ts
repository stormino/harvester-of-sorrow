import { useQuery } from '@tanstack/react-query';
import { api } from './client';
import type { Disk } from './types';

export const keys = {
  system: ['system'] as const,
  settings: ['settings'] as const,
  sources: ['sources'] as const,
  library: ['library'] as const,
  linkProviders: ['link-providers'] as const,
  ircIdentity: ['irc-identity'] as const,
  ircNetworks: ['irc-networks'] as const,
  uploads: ['uploads'] as const,
  apiTokens: ['api-tokens'] as const,
};

export const useSystem = () =>
  useQuery({ queryKey: keys.system, queryFn: api.system, refetchInterval: 30_000, staleTime: 10_000 });

export const useSettings = () => useQuery({ queryKey: keys.settings, queryFn: api.settings, staleTime: Infinity });

export const useSources = () => useQuery({ queryKey: keys.sources, queryFn: api.sources, staleTime: Infinity });

export const useLibrary = () => useQuery({ queryKey: keys.library, queryFn: api.library });

/** Link providers; polled while any of them is warming up so its progress stays current. */
export const useLinkProviders = (enabled = true) =>
  useQuery({
    queryKey: keys.linkProviders,
    queryFn: api.linkProviders,
    enabled,
    refetchInterval: (q) => (q.state.data?.some((p) => p.state === 'WARMING_UP') ? 3000 : 30_000),
  });

/** Uploads and drop-folder files waiting to be placed (the drop folder is only looked at when asked). */
export const useUploadList = () =>
  useQuery({ queryKey: keys.uploads, queryFn: api.uploads, refetchInterval: 60_000 });

export const useApiTokens = () => useQuery({ queryKey: keys.apiTokens, queryFn: api.apiTokens });

export const useIrcIdentity = () => useQuery({ queryKey: keys.ircIdentity, queryFn: api.ircIdentity });

/** IRC networks; polled more often while one is logging in. */
export const useIrcNetworks = () =>
  useQuery({
    queryKey: keys.ircNetworks,
    queryFn: api.ircNetworks,
    refetchInterval: (q) => (q.state.data?.some((n) => n.state === 'LOGGING_IN') ? 3000 : 20_000),
  });

/**
 * Free space of the media library: the movies/TV volume with the least free space.
 * The temp path is left out; it is often a separate local disk (Settings lists it).
 */
export function tightestDisk(disks: Disk[] | undefined): Disk | undefined {
  return disks
    ?.filter((d) => d.freeBytes != null && d.label !== 'temp')
    .reduce<Disk | undefined>((min, d) => (!min || d.freeBytes! < min.freeBytes! ? d : min), undefined);
}
