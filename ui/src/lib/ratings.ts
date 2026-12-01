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
