import type { MdbListInfo, SuggestionItem, SuggestionRow, Suggestions, WatchlistItem } from '../api/types';

type Rows = { rows: SuggestionRow[] };

/** A suggestion as a not-yet-saved watchlist title, for the title panel (which looks it up by name). */
export function asWatchlistItem(s: SuggestionItem): WatchlistItem {
  return {
    id: s.titleKey, titleKey: s.titleKey, contentType: s.contentType, tmdbId: s.tmdbId, title: s.title,
    year: s.year, overview: s.overview, rating: s.rating, posterUrl: s.posterUrl,
    externalUrl: `https://www.themoviedb.org/${s.contentType === 'TV' ? 'tv' : 'movie'}/${s.tmdbId}`,
    streams: [], createdAt: '', releaseDate: s.releaseDate,
    names: s.originalTitle ? [s.originalTitle] : [], waiting: false, availableSources: [], newlyAvailable: false, checking: false,
  };
}

const KINDS: [string, string, string][] = [
  ['watched', 'watched', 'watched'],
  ['favourite', 'favourite', 'favourites'],
  ['liked', 'liked', 'liked'],
  ['watchlist', 'on your watchlist', 'on your watchlist'],
  ['opened', 'looked at', 'looked at'],
  ['library', 'in the library', 'in the library'],
];

/** "Based on 42 watched · 6 favourites · 5 on your watchlist"; empty when there is nothing. */
export function basedOnLabel(basedOn: Suggestions['basedOn'] | undefined): string {
  if (!basedOn) return '';
  const parts = KINDS.filter(([k]) => (basedOn[k] ?? 0) > 0)
    .map(([k, one, many]) => `${basedOn[k]} ${basedOn[k] === 1 ? one : many}`);
  return parts.length ? `Based on ${parts.join(' · ')}` : '';
}

/** "just now", "12 min ago", "3 h ago", "yesterday", "4 days ago". */
export function updatedAgo(iso: string, now = new Date()): string {
  const min = Math.floor((now.getTime() - new Date(iso).getTime()) / 60_000);
  if (min < 2) return 'just now';
  if (min < 60) return `${min} min ago`;
  const h = Math.floor(min / 60);
  if (h < 24) return `${h} h ago`;
  const d = Math.floor(h / 24);
  return d === 1 ? 'yesterday' : `${d} days ago`;
}

/** The suggestions without one title (taken off after "not interested" or "seen it"). */
export function without<T extends Rows>(s: T, titleKey: string): T {
  return {
    ...s,
    rows: s.rows.map((r) => ({ ...r, items: r.items.filter((i) => i.titleKey !== titleKey) }))
      .filter((r) => r.items.length > 0),
  };
}

/** Finds a suggested title by key in any row. */
export function findItem(s: Rows | undefined, titleKey: string | null): SuggestionItem | undefined {
  if (!s || !titleKey) return undefined;
  for (const r of s.rows) {
    const i = r.items.find((x) => x.titleKey === titleKey);
    if (i) return i;
  }
  return undefined;
}

/** The titles the top of the tab features in turn: the best few picks that have a wide image. */
export function featured(s: Suggestions | undefined, count = 5): SuggestionItem[] {
  if (!s) return [];
  const top = s.rows.find((r) => r.kind === 'TOP') ?? s.rows[0];
  if (!top) return [];
  const wide = top.items.filter((i) => i.backdropUrl);
  return (wide.length ? wide : top.items.filter((i) => i.posterUrl)).slice(0, count);
}

/** The same TMDB poster at a size fit for a phone-wide picture. */
export function largePoster(url: string | undefined): string | undefined {
  return url?.replace('/t/p/w342/', '/t/p/w780/');
}

/** "Shows · 300 titles · 4K likes · by garycrawfordgc". */
export function listLabel(l: MdbListInfo): string {
  const kind = l.mediatype === 'movie' ? 'Films' : l.mediatype === 'show' ? 'Shows' : 'Films and shows';
  const n = (x: number) => (x >= 1000 ? `${(x / 1000).toFixed(x >= 10_000 ? 0 : 1).replace(/\.0$/, '')}K` : String(x));
  return [kind, `${n(l.items)} title${l.items === 1 ? '' : 's'}`, l.likes ? `${n(l.likes)} like${l.likes === 1 ? '' : 's'}` : null,
    l.owner ? `by ${l.owner}` : null].filter(Boolean).join(' · ');
}
