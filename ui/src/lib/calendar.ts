import type { Where } from './where';
import type { CalendarEntry, WatchlistItem } from '../api/types';

export interface Day { date: string; label: string; past: boolean; today: boolean; entries: CalendarEntry[] }

const iso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;

/** "Today", "Tomorrow", "Yesterday", or "Thu 4 Dec". */
export function dayLabel(date: string, today: Date): string {
  const t = iso(today);
  const plus = (n: number) => { const d = new Date(today); d.setDate(d.getDate() + n); return iso(d); };
  if (date === t) return 'Today';
  if (date === plus(1)) return 'Tomorrow';
  if (date === plus(-1)) return 'Yesterday';
  const [y, m, d] = date.split('-').map(Number);
  const when = new Date(y, m - 1, d);
  const label = when.toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short' }).replace(',', '');
  return y !== today.getFullYear() ? `${label} ${y}` : label;
}

/** The entries by day, in order (the server sorts them). */
export function byDay(entries: CalendarEntry[], today: Date): Day[] {
  const t = iso(today);
  const days: Day[] = [];
  for (const e of entries) {
    let day = days[days.length - 1];
    if (!day || day.date !== e.date) {
      day = { date: e.date, label: dayLabel(e.date, today), past: e.date < t, today: e.date === t, entries: [] };
      days.push(day);
    }
    day.entries.push(e);
  }
  return days;
}

/** "S02E06". */
export function episodeCode(e: CalendarEntry): string {
  return e.season != null && e.episode != null
    ? `S${String(e.season).padStart(2, '0')}E${String(e.episode).padStart(2, '0')}` : '';
}

/** The second line: "S02E06 · Six", "Out digitally", "In cinemas (Italy)". */
export function entryLine(e: CalendarEntry): string {
  if (e.kind === 'DIGITAL') return 'Out digitally: usually downloadable from now';
  if (e.kind === 'CINEMA') return 'In cinemas';
  return [episodeCode(e), e.episodeName].filter(Boolean).join(' · ');
}

/** "21:00" in the viewer's time zone, or empty when only the day is known. */
export function airTime(e: CalendarEntry): string {
  if (!e.airsAt) return '';
  return new Date(e.airsAt).toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit' });
}

/** A calendar title as a not-yet-saved watchlist item, for the title panel. */
export function asTitle(e: CalendarEntry): WatchlistItem {
  return {
    id: e.titleKey, titleKey: e.titleKey, contentType: e.contentType, tmdbId: e.tmdbId, title: e.title,
    posterUrl: e.posterUrl, streams: [], createdAt: '', names: [], waiting: false, availableSources: [],
    newlyAvailable: false, checking: false,
    externalUrl: `https://www.themoviedb.org/${e.contentType === 'TV' ? 'tv' : 'movie'}/${e.tmdbId}`,
  };
}

/**
 * What a monitored show's panel says about the entry opened: is the episode here, or when does it come.
 * Monitoring checks every night, so an aired episode that isn't here yet comes with the next check.
 */
export function whereMonitored(e: CalendarEntry, today = new Date()): Extract<Where, { kind: 'monitored' }> {
  const episode = entryLine(e);
  if (e.inLibrary) return { kind: 'monitored', episode, status: 'In your library' };
  const day = new Date(`${e.date}T00:00:00`);
  const start = new Date(today.getFullYear(), today.getMonth(), today.getDate());
  const when = day.toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short' });
  const time = airTime(e);
  return day > start || (day.getTime() === start.getTime() && e.airsAt && new Date(e.airsAt) > today)
    ? { kind: 'monitored', episode, status: `Airs ${when}${time ? ` at ${time}` : ''}: downloads by itself once VixSrc has it` }
    : { kind: 'monitored', episode, status: 'Aired, not downloaded yet: the nightly check gets it once VixSrc has it' };
}
