import { useQuery } from '@tanstack/react-query';
import { api } from '../api/client';
import type { ContentType } from '../api/types';
import { aboutFacts } from '../lib/about';
import s from './TitleAbout.module.css';

/** More about a title, as on TMDB: tagline, full plot, facts and the main cast. */
export function TitleAbout({ contentType, tmdbId, title, overview }: {
  contentType: ContentType; tmdbId?: number; title: string;
  /** Shown while TMDB is asked, and when it has no plot. */
  overview?: string;
}) {
  const about = useQuery({
    queryKey: ['about', contentType, tmdbId],
    queryFn: () => api.about(contentType, tmdbId!),
    enabled: tmdbId != null,
    staleTime: 24 * 60 * 60_000,
    retry: false,
  });
  const a = about.data;
  const plot = a?.overview || overview;
  const facts = a ? aboutFacts(a, contentType, title) : [];
  const isTV = contentType === 'TV';

  return (
    <div className={s.about} data-testid="title-about">
      {a?.tagline && <p className={s.tagline}>{a.tagline}</p>}
      {plot && (
        <section>
          <h4 className={s.h}>Plot</h4>
          <p className={s.plot}>{plot}</p>
        </section>
      )}
      {about.isLoading && (
        <div className={s.skel} aria-label="Loading details">
          {[70, 55, 80, 45].map((w, i) => <span key={i} style={{ width: `${w}%` }} />)}
        </div>
      )}
      {facts.length > 0 && (
        <dl className={s.facts}>
          {facts.map((f) => (
            <div key={f.label} className={s.fact}>
              <dt>{f.label}</dt>
              <dd>{f.value}</dd>
            </div>
          ))}
        </dl>
      )}
      {a && a.cast.length > 0 && (
        <section>
          <h4 className={s.h}>Cast</h4>
          <ul className={s.cast}>
            {a.cast.map((c) => (
              <li key={c.name + (c.character ?? '')} className={s.person}>
                <div className={s.photo}>
                  {c.photoUrl
                    ? <img src={c.photoUrl} alt="" loading="lazy" referrerPolicy="no-referrer"
                        onError={(e) => { e.currentTarget.style.display = 'none'; }} />
                    : <span>{initials(c.name)}</span>}
                </div>
                <span className={s.name}>{c.name}</span>
                {c.character && <span className={s.role}>{c.character}</span>}
                {isTV && c.episodes != null && <span className={s.eps}>{c.episodes} ep.</span>}
              </li>
            ))}
          </ul>
        </section>
      )}
      {tmdbId != null && (a || about.isError) && (
        <a className={s.more} href={`https://www.themoviedb.org/${isTV ? 'tv' : 'movie'}/${tmdbId}`}
          target="_blank" rel="noopener noreferrer">
          {about.isError ? 'Details are not available right now. See it on TMDB ↗' : 'More on TMDB ↗'}
        </a>
      )}
    </div>
  );
}

const initials = (name: string) => name.split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0]).join('').toUpperCase();
