import type { TitleRating } from '../api/types';

/** Only TMDB titles ("MOVIE:603", "TV:1399") have ratings; sorted and unique, so the query key is stable. */
export function ratingKeys(keys: (string | null | undefined)[]): string[] {
  return [...new Set(keys.filter((k): k is string => !!k && /^(MOVIE|TV):\d+$/.test(k)))].sort();
}

/** Rotten Tomatoes calls 60% and up "fresh". */
export const isFresh = (score: number) => score >= 60;

/** "Rotten Tomatoes: 83% critics, 85% audience" for a tooltip and screen readers. */
export function ratingLabel(r: TitleRating): string {
  const parts = [
    r.tomatometer != null ? `${r.tomatometer}% critics` : null,
    r.audience != null ? `${r.audience}% audience` : null,
  ].filter(Boolean);
  return `Rotten Tomatoes: ${parts.join(', ')}`;
}

/** How often to ask again while titles are being looked up: every 3 s, then give up after a minute. */
export function pollAfter(pending: number, polls: number): number | false {
  return pending > 0 && polls < 20 ? 3000 : false;
}

/** "2.3M", "680K", "950". */
export function compactCount(n: number): string {
  if (n >= 1e6) return `${(n / 1e6).toFixed(n >= 1e7 ? 0 : 1).replace(/\.0$/, '')}M`;
  if (n >= 1e3) return `${Math.round(n / 1e3)}K`;
  return String(n);
}

export interface SiteScore { site: string; value: string; label: string }

/** The scores besides Rotten Tomatoes, in each site's own scale: IMDb 8.7, Metacritic 73, Letterboxd 4.2. */
export function otherScores(r: TitleRating | undefined): SiteScore[] {
  if (!r) return [];
  const out: SiteScore[] = [];
  if (r.imdb != null) {
    const v = (r.imdb / 10).toFixed(1);
    out.push({ site: 'IMDb', value: v, label: `IMDb ${v}/10${r.imdbVotes ? ` (${compactCount(r.imdbVotes)} votes)` : ''}` });
  }
  if (r.metacritic != null) {
    out.push({ site: 'Metacritic', value: String(r.metacritic), label: `Metascore ${r.metacritic}/100` });
  }
  if (r.letterboxd != null) {
    const v = (r.letterboxd / 20).toFixed(1);
    out.push({ site: 'Letterboxd', value: v, label: `Letterboxd ${v}/5` });
  }
  return out;
}
