import type { ContentType, TitleAbout } from '../api/types';

export interface Fact { label: string; value: string }

const day = (iso?: string) => {
  if (!iso) return undefined;
  const d = new Date(`${iso}T00:00:00`);
  return Number.isNaN(d.getTime()) ? undefined : d.toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' });
};

/** 136 → "2 h 16 min", 59 → "59 min". */
export function duration(minutes: number): string {
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return h ? `${h} h${m ? ` ${m} min` : ''}` : `${m} min`;
}

const list = (xs: string[]) => xs.join(', ');

/** The facts row of a title's panel, in reading order; missing ones are left out. */
export function aboutFacts(a: TitleAbout, type: ContentType, title: string): Fact[] {
  const tv = type === 'TV';
  const facts: (Fact | false | undefined)[] = [];
  if (tv) {
    const from = a.releaseDate?.slice(0, 4);
    const to = a.lastAirDate?.slice(0, 4);
    const ended = a.status === 'Ended' || a.status === 'Canceled';
    const years = from ? (ended && to && to !== from ? `${from}–${to}` : ended ? from : `${from}–`) : undefined;
    facts.push(years ? { label: 'Aired', value: [years, a.status].filter(Boolean).join(' · ') } : a.status ? { label: 'Status', value: a.status } : undefined);
    const size = [a.seasons && `${a.seasons} season${a.seasons > 1 ? 's' : ''}`, a.episodes && `${a.episodes} episodes`,
      a.runtime && `${duration(a.runtime)} each`].filter(Boolean).join(' · ');
    facts.push(size ? { label: 'Length', value: size } : undefined);
  } else {
    const released = day(a.releaseDate);
    facts.push(released ? { label: 'Released', value: released + (a.status && a.status !== 'Released' ? ` · ${a.status}` : '') } : undefined);
    facts.push(a.runtime ? { label: 'Runtime', value: duration(a.runtime) } : undefined);
  }
  facts.push(a.genres.length > 0 && { label: 'Genres', value: list(a.genres) });
  facts.push(a.directors.length > 0 && { label: tv ? 'Created by' : a.directors.length > 1 ? 'Directors' : 'Director', value: list(a.directors) });
  facts.push(a.writers.length > 0 && { label: 'Writers', value: list(a.writers) });
  facts.push(a.networks.length > 0 && { label: 'Network', value: list(a.networks) });
  facts.push(a.countries.length > 0 && { label: a.countries.length > 1 ? 'Countries' : 'Country', value: list(a.countries) });
  const original = a.originalTitle && a.originalTitle.trim().toLowerCase() !== title.trim().toLowerCase() ? a.originalTitle : undefined;
  facts.push(!!(a.originalLanguage || original) && {
    label: 'Original', value: [original && `“${original}”`, a.originalLanguage].filter(Boolean).join(' · '),
  });
  return facts.filter((f): f is Fact => !!f);
}
