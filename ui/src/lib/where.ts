import type { WatchlistItem } from '../api/types';
import { notYetLabel } from './titles';
import { whereAvailable } from './watchlist';

/** What a title's panel says about where it can be downloaded, before any search. */
export type Where =
  /** Just saved: the server is looking it up. */
  | { kind: 'checking' }
  /** Saved, no source had it: checked every day. */
  | { kind: 'waiting'; label: string }
  /** Known to be on these sources (may be empty: downloadable, source not recorded). */
  | { kind: 'found'; sources: string[] }
  /** A monitored show (calendar): HoS downloads new episodes itself. */
  | { kind: 'monitored'; episode: string; status: string }
  /** Not saved and not known: the search will tell. {@code label}: what is known ("Not on VixSrc", "Out 12 Dec"). */
  | { kind: 'unknown'; label?: string };

export function whereSaved(i: WatchlistItem): Where {
  if (i.checking) return { kind: 'checking' };
  if (i.waiting) return { kind: 'waiting', label: notYetLabel(i.releaseDate) };
  return { kind: 'found', sources: whereAvailable(i) };
}

/** A For you title: only VixSrc is known (the engine checks it); RaiPlay and XDCC need a search. */
export function whereSuggested(onVixSrc: boolean, releaseDate?: string, today = new Date()): Where {
  if (onVixSrc) return { kind: 'found', sources: ['VIXSRC'] };
  const notYet = notYetLabel(releaseDate, today);
  return { kind: 'unknown', label: notYet.startsWith('Out') ? notYet : 'Not on VixSrc' };
}

export const sourceName = (x: string) => ({ VIXSRC: 'VixSrc', RAIPLAY: 'RaiPlay', XDCC: 'XDCC' } as Record<string, string>)[x] ?? x;
