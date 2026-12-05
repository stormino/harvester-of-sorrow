import { useQuery } from '@tanstack/react-query';
import { useMemo, useState } from 'react';
import { useNavigate } from 'react-router';
import { api } from '../api/client';
import type { CalendarEntry } from '../api/types';
import { Button } from '../components/Button';
import { CalendarIcon } from '../components/Icons';
import { airTime, asTitle, byDay, entryLine, whereMonitored } from '../lib/calendar';
import { useWatchlist } from '../lib/useWatchlist';
import { groupFromItem } from '../lib/watchlist';
import { whereSaved } from '../lib/where';
import { InfoPanel } from './InfoPanel';
import base from './Screen.module.css';
import s from './CalendarScreen.module.css';

/** What's coming: episodes of the monitored and saved shows, and when the saved films come out. */
export function CalendarScreen() {
  const q = useQuery({ queryKey: ['calendar'], queryFn: api.calendar, staleTime: 10 * 60_000 });
  const [past, setPast] = useState(false);
  const [open, setOpen] = useState<CalendarEntry | null>(null);
  const days = useMemo(() => byDay(q.data?.entries ?? [], new Date()), [q.data]);
  const shown = past ? days : days.filter((d) => !d.past);
  const hiddenPast = days.filter((d) => d.past).reduce((n, d) => n + d.entries.length, 0);

  return (
    <div className={`${base.screen} ${base.narrow}`}>
      <div className={s.head}>
        <div>
          <h2 className={base.title}>Calendar</h2>
          <p className={s.sub}>New episodes of your monitored and saved shows, and when your saved films come out.</p>
        </div>
        {hiddenPast > 0 && (
          <Button variant="ghost" size="sm" onClick={() => setPast((p) => !p)} data-testid="calendar-past">
            {past ? 'Hide last week' : `Show last week (${hiddenPast})`}
          </Button>
        )}
      </div>

      {q.isLoading && <p className={s.loading}><CalendarIcon size={16} /> Looking up air dates… the first time takes a few seconds.</p>}
      {q.error && <div className={base.empty}><span className={base.error}>Could not load the calendar: {q.error.message}</span></div>}
      {q.data && shown.length === 0 && (
        <div className={base.empty}>
          Nothing coming up in the next three months. Monitor shows in Library, or save shows and films to your
          watchlist, and they show up here.
        </div>
      )}

      {shown.map((d) => (
        <section key={d.date} className={`${s.day} ${d.past ? s.past : ''}`} data-testid="calendar-day" data-date={d.date}>
          <h3 className={`${s.dayLabel} ${d.today ? s.today : ''}`}>{d.label}</h3>
          <ul className={s.list}>
            {d.entries.map((e) => <Entry key={`${e.titleKey}-${e.kind}-${e.season}-${e.episode}`} e={e} past={d.past} onOpen={() => setOpen(e)} />)}
          </ul>
        </section>
      ))}

      {open && <CalendarPanel key={open.titleKey} entry={open} onClose={() => setOpen(null)} />}
    </div>
  );
}

function Entry({ e, past, onOpen }: { e: CalendarEntry; past: boolean; onOpen: () => void }) {
  const time = airTime(e);
  const isTV = e.contentType === 'TV';
  return (
    <li>
      <button type="button" className={s.entry} onClick={onOpen} data-testid="calendar-entry">
        <span className={`${s.poster} ${isTV ? s.tv : ''}`}>
          {e.posterUrl
            ? <img src={e.posterUrl} alt="" loading="lazy" referrerPolicy="no-referrer"
                onError={(ev) => { ev.currentTarget.style.display = 'none'; }} />
            : <span>{isTV ? 'tv' : 'film'}</span>}
        </span>
        <span className={s.text}>
          <span className={s.title}>{e.title}</span>
          <span className={s.line}>{entryLine(e)}</span>
          <span className={s.chips}>
            {e.note && <span className={`${s.chip} ${s.note}`}>{e.note}</span>}
            {e.inLibrary && <span className={`${s.chip} ${s.have}`}>In library</span>}
            {e.monitored && !e.inLibrary && !past && <span className={s.chip} title="A monitored show: HoS downloads it by itself once it's out (in Italian when available)">Auto-download</span>}
            {e.kind === 'DIGITAL' && <span className={s.chip}>Digital</span>}
            {!e.monitored && e.onWatchlist && <span className={s.chip}>Watchlist</span>}
          </span>
        </span>
        {time && <span className={s.time}>{time}</span>}
      </button>
    </li>
  );
}

/**
 * A calendar title: a monitored show says whether the episode is here or when it comes, with a link to the
 * Library; a saved title says what the watchlist knows. Then the details, and a search button.
 */
function CalendarPanel({ entry, onClose }: { entry: CalendarEntry; onClose: () => void }) {
  const watchlist = useWatchlist();
  const navigate = useNavigate();
  const saved = watchlist.saved(entry.titleKey);
  return (
    <InfoPanel group={groupFromItem(saved ?? asTitle(entry))} onClose={onClose} availabilityKnown={false}
      where={entry.monitored ? whereMonitored(entry) : saved ? whereSaved(saved) : { kind: 'unknown' }}
      onLibrary={entry.monitored ? () => navigate(`/library?${new URLSearchParams({ q: entry.title })}`) : undefined}
      onFind={() => navigate(`/?q=${encodeURIComponent(entry.title)}`)} />
  );
}
