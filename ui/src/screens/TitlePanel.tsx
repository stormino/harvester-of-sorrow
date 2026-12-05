import { type ReactNode, useState } from 'react';
import { useRatings } from '../api/ratings';
import { sourceLabel } from '../components/Badge';
import { Dialog } from '../components/Dialog';
import { SearchIcon, StarIcon } from '../components/Icons';
import { SiteScores } from '../components/SiteScores';
import { Tomato } from '../components/Tomato';
import { bestRelease, notYetLabel, type TitleGroup } from '../lib/titles';
import { useWatchlist } from '../lib/useWatchlist';
import { SaveButton, TrailerLink } from './TitleActions';
import { StreamForm } from './StreamForm';
import { XdccReleases } from './XdccReleases';
import s from './TitlePanel.module.css';

/** Tab ids: a streaming source (VIXSRC, RAIPLAY) or XDCC. */
type Tab = string;

/** Everything about one title: details, and one tab per place it can be downloaded from. */
export function TitlePanel({ group, onClose, xdccLoading, extraActions, sourcesLoading, onSearchXdcc, availabilityKnown = true }: {
  group: TitleGroup; onClose: () => void;
  /** XDCC releases are still being looked up (title opened from the watchlist). */
  xdccLoading?: boolean;
  /** More buttons next to the trailer and watchlist ones (the suggestions' feedback). */
  extraActions?: ReactNode;
  /** VixSrc and RaiPlay are still being asked. */
  sourcesLoading?: boolean;
  /** XDCC is not looked up here: this button opens the search page instead. */
  onSearchXdcc?: () => void;
  /** False when the group may not list every source (For you): saving lets the server look it up. */
  availabilityKnown?: boolean;
}) {
  const watchlist = useWatchlist();
  const tabs: { id: Tab; label: string; note: string }[] = [
    ...group.streams.map((r) => ({
      id: r.source as string,
      label: sourceLabel(r.source),
      note: r.contentType === 'TV' && r.seasons.length
        ? `${r.seasons.length} season${r.seasons.length > 1 ? 's' : ''}` : 'direct download',
    })),
    ...(group.xdcc.length ? [{ id: 'XDCC', label: 'XDCC', note: [`${group.xdcc.length} release${group.xdcc.length > 1 ? 's' : ''}`, bestRelease(group.xdcc)].filter(Boolean).join(' · ') }]
      : xdccLoading ? [{ id: 'XDCC', label: 'XDCC', note: 'searching…' }] : []),
  ];
  // Follow the first source until the user picks a tab, so sources that arrive later (a title opened
  // from the watchlist or For you) take over without remounting the panel.
  const [picked, setTab] = useState<Tab | null>(null);
  const tab: Tab = picked != null && tabs.some((t) => t.id === picked) ? picked : (tabs[0]?.id ?? 'XDCC');
  const stream = group.streams.find((r) => r.source === tab);
  const saved = watchlist.saved(group.key);

  return (
    <Dialog open title={group.title} onClose={onClose} width={620} variant="drawer"
      testId="title-panel"
      header={<TitleHeader group={group} extraActions={extraActions} availabilityKnown={availabilityKnown} />}>
      {tabs.length > 1 && (
        <div className={s.tabs} role="tablist" aria-label="Download from">
          {tabs.map((t) => (
            <button key={t.id} type="button" role="tab" aria-selected={tab === t.id} data-value={t.id}
              className={`${s.tab} ${tab === t.id ? s.tabOn : ''} ${s[`src${t.id}`] ?? ''}`} onClick={() => setTab(t.id)}>
              <span className={s.tabLabel}>{t.label}</span>
              <span className={s.tabNote}>{t.note}</span>
            </button>
          ))}
        </div>
      )}
      {tabs.length === 1 && <div className={s.single}>Download from <strong>{tabs[0].label}</strong></div>}

      {tabs.length === 0 && sourcesLoading && <div className={s.single}>Looking for {group.title} on VixSrc and RaiPlay…</div>}
      {tabs.length === 0 && !sourcesLoading && (
        <div className={s.notYet} data-testid="not-yet-panel">
          <strong>{notYetLabel(group.releaseDate)}</strong>
          {saved
            ? <p>On your watchlist: HoS looks for it on VixSrc, RaiPlay and XDCC every day and marks it
                <em> Available for download</em> as soon as one has it.</p>
            : <p>No source has it yet. Save it to your watchlist (above): HoS looks for it every day and marks it
                <em> Available for download</em> as soon as it can be downloaded.</p>}
        </div>
      )}
      {tabs.length === 0 ? null : stream
        ? <StreamForm key={stream.source} item={stream} onQueued={onClose} />
        : group.xdcc.length === 0 && xdccLoading
          ? <div className={s.single}>Searching XDCC for {group.title}…</div>
          : <XdccReleases group={group} onQueued={onClose} />}
      {onSearchXdcc && !sourcesLoading && (
        <div className={s.xdccSearch}>
          <span>Looking for a particular release, quality or language?</span>
          <button type="button" className={s.xdccSearchBtn} onClick={onSearchXdcc} data-testid="search-xdcc">
            <SearchIcon size={14} /> Search XDCC
          </button>
        </div>
      )}
    </Dialog>
  );
}

/** Poster, names, scores, plot, and the trailer and watchlist buttons: the top of a title's panel. */
export function TitleHeader({ group, extraActions, availabilityKnown = true, overview = true }: {
  group: TitleGroup; extraActions?: ReactNode; availabilityKnown?: boolean;
  /** False when the panel shows the full plot further down. */
  overview?: boolean;
}) {
  const watchlist = useWatchlist();
  const ratings = useRatings([group.key]);
  const isTV = group.contentType === 'TV';
  const saved = watchlist.saved(group.key);
  return (
    <div className={`${s.head} ${isTV ? s.tv : ''}`}>
      <div className={s.poster}>
        {group.posterUrl
          ? <img src={group.posterUrl} alt="" referrerPolicy="no-referrer"
              onError={(e) => { e.currentTarget.style.display = 'none'; }} />
          : <span>{isTV ? 'tv' : 'film'}</span>}
      </div>
      <div className={s.headText}>
        <h3 className={s.title}>{group.title}</h3>
        {group.localTitle && <div className={s.localTitle}>{group.localTitle}</div>}
        <div className={s.meta}>
          <span className={s.kind}>{isTV ? 'TV' : 'Film'}</span>
          {group.year && <span>{group.year}</span>}
          {group.rating != null && group.rating > 0 && (
            <span className={s.rating}><StarIcon size={12} />{group.rating.toFixed(1)}</span>
          )}
          <Tomato rating={ratings[group.key]} full />
          {group.externalUrl && (
            <a href={group.externalUrl} target="_blank" rel="noopener noreferrer" className={s.ext}>
              {group.externalUrl.includes('raiplay') ? 'RaiPlay' : 'TMDB'} ↗
            </a>
          )}
        </div>
        <SiteScores rating={ratings[group.key]} />
        {overview && group.overview && <p className={s.overview}>{group.overview}</p>}
      </div>
      {/* Beside the poster on wide screens; across the panel, below it, on phones */}
      <div className={s.headActions}>
        <TrailerLink contentType={group.contentType} tmdbId={group.tmdbId} />
        <SaveButton labelled saved={!!saved} title={group.title}
          onToggle={() => void watchlist.toggle(group, availabilityKnown)} />
        {extraActions}
      </div>
    </div>
  );
}
