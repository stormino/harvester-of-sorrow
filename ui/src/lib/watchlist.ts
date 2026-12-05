import type { SearchResult, WatchlistItem, WatchlistRequest, XdccTitle } from '../api/types';
import { downloadable, mergeTitles, normalize, type TitleGroup } from './titles';

/**
 * What the server stores for a title found by search. {@code known}: the group says everywhere it can be
 * downloaded from (the search page). When not (a For you title), a title with no source found is sent as
 * "unknown" and the server looks it up right after saving it.
 */
export function requestFromGroup(g: TitleGroup, known = true): WatchlistRequest {
  return {
    titleKey: g.key,
    contentType: g.contentType,
    tmdbId: g.tmdbId,
    title: g.title,
    year: g.year,
    overview: g.overview,
    rating: g.rating,
    posterUrl: g.posterUrl,
    externalUrl: g.externalUrl,
    streams: g.streams,
    releaseDate: g.releaseDate,
    // Other names (original, Italian): the daily check looks a waiting title up by each of them
    names: [...new Set(g.names.filter((n) => n && normalize(n) !== normalize(g.title)))],
    available: downloadable(g) ? true : known ? false : undefined,
  };
}

/** Shown on the button straight away, until the server's copy is back. */
export function placeholderItem(req: WatchlistRequest, now = new Date()): WatchlistItem {
  return {
    id: `pending:${req.titleKey}`, titleKey: req.titleKey, contentType: req.contentType, tmdbId: req.tmdbId,
    title: req.title, year: req.year, overview: req.overview, rating: req.rating, posterUrl: req.posterUrl,
    externalUrl: req.externalUrl, streams: req.streams ?? [], createdAt: now.toISOString(), releaseDate: req.releaseDate,
    names: req.names ?? [], waiting: req.available !== true, availableSources: [], newlyAvailable: false,
    checking: req.available === undefined,
  };
}

export const isPending = (i: WatchlistItem) => i.id.startsWith('pending:');

/** Where a saved title can be downloaded from, as far as HoS knows: what the search found, then the checks. */
export function whereAvailable(i: WatchlistItem): string[] {
  const out: string[] = [];
  for (const s of [...i.streams.map((r) => r.source as string), ...i.availableSources]) {
    if (!out.includes(s)) out.push(s);
  }
  return out;
}

/** Saving a removed item again (Undo). */
export function requestFromItem(i: WatchlistItem): WatchlistRequest {
  return {
    titleKey: i.titleKey, contentType: i.contentType, tmdbId: i.tmdbId, title: i.title, year: i.year,
    overview: i.overview, rating: i.rating, posterUrl: i.posterUrl, externalUrl: i.externalUrl, streams: i.streams,
    releaseDate: i.releaseDate, names: i.names, available: !i.waiting,
  };
}

/**
 * The title panel's view of a saved title: where it can be downloaded now. {@code streams} and
 * {@code xdcc} are a fresh search by title (matched the same way as on the search page); until the
 * streaming search is back, the saved streaming results stand in.
 */
export function groupFromItem(i: WatchlistItem, xdcc: XdccTitle[] = [], streams?: SearchResult[]): TitleGroup {
  const groups = mergeTitles(streams ?? i.streams, xdcc, i.title);
  const match = groups.find((g) => g.key === i.titleKey)
    ?? groups.find((g) => g.contentType === i.contentType && i.tmdbId != null && g.tmdbId === i.tmdbId)
    ?? groups.find((g) => g.contentType === i.contentType && normalize(g.title) === normalize(i.title)
      && (g.year == null || i.year == null || Math.abs(g.year - i.year) <= 1));
  const base: TitleGroup = {
    key: i.titleKey, title: i.title, year: i.year, contentType: i.contentType, tmdbId: i.tmdbId,
    posterUrl: i.posterUrl, overview: i.overview, rating: i.rating, externalUrl: i.externalUrl,
    streams: i.streams, xdcc: [], xdccRelevance: -1, names: [i.title, ...(i.names ?? [])], relevance: 0,
    releaseDate: i.releaseDate,
  };
  if (!match) return { ...base, streams: streams ? [] : i.streams };
  // Saved details first; the fresh match fills the gaps and says where to download from now.
  return {
    ...base,
    tmdbId: base.tmdbId ?? match.tmdbId,
    year: base.year ?? match.year,
    overview: base.overview ?? match.overview,
    rating: base.rating ?? match.rating,
    posterUrl: base.posterUrl ?? match.posterUrl,
    externalUrl: base.externalUrl ?? match.externalUrl,
    releaseDate: base.releaseDate ?? match.releaseDate,
    localTitle: match.localTitle,
    streams: match.streams,
    xdcc: match.xdcc,
  };
}

/** Where to look for a saved title on the search page: the name that found it, else its title. */
export function searchHref(i: WatchlistItem): string {
  return `/?${new URLSearchParams({ q: i.availableQuery ?? i.title }).toString()}`;
}

/** Newly available first, then the rest as saved (most recent first). */
export function sortWatchlist(items: WatchlistItem[]): WatchlistItem[] {
  return [...items].sort((a, b) => Number(b.newlyAvailable) - Number(a.newlyAvailable));
}
