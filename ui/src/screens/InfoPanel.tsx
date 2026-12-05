import type { ReactNode } from 'react';
import { Button } from '../components/Button';
import { Dialog } from '../components/Dialog';
import { FolderIcon, SearchIcon } from '../components/Icons';
import type { TitleGroup } from '../lib/titles';
import { sourceName, type Where } from '../lib/where';
import { TitleAbout } from './TitleAbout';
import { TitleHeader } from './TitlePanel';
import s from './InfoPanel.module.css';

/**
 * A title to decide about (watchlist, For you, calendar): where it can be downloaded from, as far as HoS knows,
 * then plot, facts and cast from TMDB. Nothing is searched here: the button opens the search page, which
 * looks the title up for real and downloads it.
 */
export function InfoPanel({ group, where, onFind, onClose, onLibrary, extraActions, availabilityKnown = true }: {
  group: TitleGroup; where: Where; onFind: () => void; onClose: () => void;
  /** A monitored show: opens it in the Library. */
  onLibrary?: () => void;
  /** More buttons next to the trailer and watchlist ones (For you's feedback). */
  extraActions?: ReactNode;
  /** False when saving it should let the server look it up (For you, calendar). */
  availabilityKnown?: boolean;
}) {
  const find = (label: string, variant: 'primary' | 'secondary') => (
    <Button variant={variant} icon={<SearchIcon size={15} />} onClick={onFind} data-testid="find-it">{label}</Button>
  );
  return (
    <Dialog open title={group.title} onClose={onClose} width={620} variant="drawer" testId="title-panel"
      header={<TitleHeader group={group} overview={false} extraActions={extraActions} availabilityKnown={availabilityKnown} />}>
      {where.kind === 'checking' && (
        <div className={s.where} data-testid="where">
          <span className={s.label}>Looking for it on VixSrc, RaiPlay and XDCC…</span>
          {find('Search now', 'secondary')}
        </div>
      )}
      {where.kind === 'waiting' && (
        <div className={`${s.where} ${s.waiting}`} data-testid="where">
          <div>
            <strong>{where.label}</strong>
            <p>HoS looks for it on VixSrc, RaiPlay and XDCC every day and marks it <em>Available for download</em> as
              soon as one has it.</p>
          </div>
          {find('Search anyway', 'secondary')}
        </div>
      )}
      {where.kind === 'found' && (
        <div className={`${s.where} ${s.found}`} data-testid="where">
          <div>
            <span className={s.label}>{where.sources.length ? 'Available on' : 'Can be downloaded'}</span>
            {where.sources.length > 0 && <strong className={s.sources}>{where.sources.map(sourceName).join(' · ')}</strong>}
          </div>
          {find('Search to download', 'primary')}
        </div>
      )}
      {where.kind === 'monitored' && (
        <div className={`${s.where} ${s.found} ${s.stack}`} data-testid="where">
          <div>
            <strong>Monitored</strong> <span className={s.note}>· new episodes download by themselves</span>
            <p><span className={s.episode}>{where.episode}</span>: {where.status}</p>
          </div>
          <div className={s.buttons}>
            {onLibrary && (
              <Button variant="primary" icon={<FolderIcon size={15} />} onClick={onLibrary} data-testid="open-library">
                Open in Library
              </Button>
            )}
            {find('Search', 'secondary')}
          </div>
        </div>
      )}
      {where.kind === 'unknown' && (
        <div className={s.where} data-testid="where">
          <div>
            <strong>{where.label ?? 'Where to get it'}</strong>
            <p>{where.label ? 'The search also looks on RaiPlay and XDCC.' : 'The search looks on VixSrc, RaiPlay and XDCC.'}</p>
          </div>
          {find('Search', 'primary')}
        </div>
      )}
      <TitleAbout contentType={group.contentType} tmdbId={group.tmdbId} title={group.title} overview={group.overview} />
    </Dialog>
  );
}
