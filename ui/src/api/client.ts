import type {
  ApiToken, Calendar, CheckResult, CreatedApiToken, UploadInfo, NotificationSettings, NotificationSettingsRequest, ClearResult, FollowedLists, MdbListInfo, IrcIdentity, IrcIdentityRequest, IrcNetwork, ContentType, DownloadRequest, Episode, LibraryEntry, LinkDownloadRequest, MediaInfo,
  LinkProvider, LinkResolution, MonitoredShow, TmdbMatch, XdccSearch, XdccStatus,
  MonitoredShowRequest, Ratings, SearchResult, SearchType, Settings, Source, SourcesInfo,
  SuggestionRow, SuggestionsView, SuggestionVerdict, SystemInfo, Task, TitleAbout, ToolCheck, Trailer, WatchlistItem, WatchlistRequest,
} from './types';

const BASE = '/api/v1';

/** An RFC 7807 error returned by the API (or a network failure). */
export class ApiError extends Error {
  constructor(readonly status: number, message: string) {
    super(message);
    this.name = 'ApiError';
  }
}

/** The RFC 7807 detail of an error response, as an ApiError. */
async function problemOf(res: Response): Promise<ApiError> {
  let detail = `${res.status} ${res.statusText}`;
  try {
    const problem = await res.json();
    detail = problem.detail || problem.title || detail;
  } catch {
    // not JSON
  }
  return new ApiError(res.status, detail);
}

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  let res: Response;
  try {
    res = await fetch(BASE + path, {
      method,
      headers: body !== undefined ? { 'Content-Type': 'application/json' } : undefined,
      body: body !== undefined ? JSON.stringify(body) : undefined,
    });
  } catch {
    throw new ApiError(0, 'Cannot reach the server');
  }
  if (!res.ok) {
    throw await problemOf(res);
  }
  if (res.status === 204) {
    return undefined as T;
  }
  return res.json() as Promise<T>;
}

const enc = encodeURIComponent;

export const api = {
  search: (query: string, type: SearchType, source?: Source) =>
    request<SearchResult[]>('GET', `/search?query=${enc(query)}&type=${type}${source ? `&source=${source}` : ''}`),
  sources: () => request<SourcesInfo>('GET', '/sources'),
  episodes: (source: Source, sourceRef: string, season?: number, title?: string) =>
    request<Episode[]>('POST', '/content/episodes', { source, sourceRef, season, title }),
  trailer: (contentType: ContentType, tmdbId: number) =>
    request<Trailer>('GET', `/content/trailer?contentType=${contentType}&tmdbId=${tmdbId}`),
  about: (contentType: ContentType, tmdbId: number) =>
    request<TitleAbout>('GET', `/content/about?contentType=${contentType}&tmdbId=${tmdbId}`),
  watchlist: () => request<WatchlistItem[]>('GET', '/watchlist'),
  ratings: (titles: string[]) => request<Ratings>('GET', `/ratings?titles=${enc(titles.join(','))}`),
  addToWatchlist: (req: WatchlistRequest) => request<WatchlistItem>('POST', '/watchlist', req),
  removeFromWatchlist: (id: string) => request<void>('DELETE', `/watchlist/${enc(id)}`),
  markWatchlistSeen: (id: string) => request<WatchlistItem>('POST', `/watchlist/${enc(id)}/seen`),
  checkWatchlist: () => request<WatchlistItem[]>('POST', '/watchlist/check'),
  suggestions: () => request<SuggestionsView>('GET', '/suggestions'),
  calendar: () => request<Calendar>('GET', '/calendar'),
  notifications: () => request<NotificationSettings>('GET', '/notifications'),
  updateNotifications: (req: NotificationSettingsRequest) => request<NotificationSettings>('PUT', '/notifications', req),
  newNotificationTopic: () => request<NotificationSettings>('POST', '/notifications/topic'),
  testNotification: () => request<void>('POST', '/notifications/test'),
  lists: () => request<FollowedLists>('GET', '/lists'),
  searchLists: (query: string) => request<MdbListInfo[]>('GET', `/lists/search?query=${enc(query)}`),
  followList: (listId: number, autoWatchlist: boolean) => request<FollowedLists>('POST', '/lists', { listId, autoWatchlist }),
  setListAutoWatchlist: (listId: number, autoWatchlist: boolean) =>
    request<FollowedLists>('PUT', `/lists/${listId}`, { autoWatchlist }),
  unfollowList: (listId: number) => request<FollowedLists>('DELETE', `/lists/${listId}`),
  listRows: () => request<SuggestionRow[]>('GET', '/lists/rows'),
  refreshSuggestions: () => request<SuggestionsView>('POST', '/suggestions/refresh'),
  suggestionFeedback: (contentType: ContentType, tmdbId: number, verdict: SuggestionVerdict, title?: string) =>
    request<SuggestionsView>('POST', '/suggestions/feedback', { contentType, tmdbId, verdict, title }),
  undoSuggestionFeedback: (contentType: ContentType, tmdbId: number) =>
    request<SuggestionsView>('DELETE', `/suggestions/feedback/${contentType}/${tmdbId}`),
  recordSearch: (query: string) => request<void>('POST', '/activity/search', { query }),
  recordOpen: (contentType: ContentType, tmdbId: number, title?: string) =>
    request<void>('POST', '/activity/open', { contentType, tmdbId, title }),
  mediaInfo: (source: Source, contentType: ContentType, sourceRef: string) =>
    request<MediaInfo>('POST', '/content/media-info', { source, contentType, sourceRef }),

  downloads: () => request<Task[]>('GET', '/downloads'),
  createDownload: (req: DownloadRequest) => request<Task[]>('POST', '/downloads', req),
  cancel: (id: string) => request<Task>('POST', `/downloads/${enc(id)}/cancel`),
  retry: (id: string) => request<Task>('POST', `/downloads/${enc(id)}/retry`),
  clearFinished: () => request<ClearResult>('DELETE', '/downloads?state=finished'),

  library: () => request<LibraryEntry[]>('GET', '/library'),
  addMonitored: (req: MonitoredShowRequest) => request<MonitoredShow>('POST', '/library/monitored', req),
  updateMonitored: (id: string, req: MonitoredShowRequest) =>
    request<MonitoredShow>('PUT', `/library/monitored/${enc(id)}`, req),
  removeMonitored: (id: string) => request<void>('DELETE', `/library/monitored/${enc(id)}`),
  setMonitoring: (id: string, enabled: boolean) =>
    request<MonitoredShow>('POST', `/library/monitored/${enc(id)}/${enabled ? 'enable' : 'disable'}`),
  checkNow: (id: string) => request<CheckResult>('POST', `/library/monitored/${enc(id)}/check`),

  linkProviders: () => request<LinkProvider[]>('GET', '/links/providers'),
  resolveLink: (url: string, provider?: string) =>
    request<LinkResolution>('POST', '/links/resolve', { url, provider: provider || undefined }),
  linkTmdb: (query: string, type: ContentType, year?: number) =>
    request<TmdbMatch[]>('GET', `/links/tmdb?query=${enc(query)}&type=${type}${year ? `&year=${year}` : ''}`),
  createLinkDownload: (req: LinkDownloadRequest) => request<Task[]>('POST', '/links/downloads', req),
  resolveLinks: (urls: string[], name?: string) =>
    request<LinkResolution>('POST', '/links/resolve-batch', { urls, name: name || undefined }),

  uploads: () => request<UploadInfo[]>('GET', '/uploads'),
  /** tus termination: needs the Tus-Resumable header, so not through `request`. */
  deleteUpload: async (id: string) => {
    let res: Response;
    try {
      res = await fetch(`${BASE}/uploads/${enc(id)}`, { method: 'DELETE', headers: { 'Tus-Resumable': '1.0.0' } });
    } catch {
      throw new ApiError(0, 'Cannot reach the server');
    }
    if (!res.ok) {
      throw await problemOf(res);
    }
  },
  apiTokens: () => request<ApiToken[]>('GET', '/tokens'),
  createApiToken: (name: string) => request<CreatedApiToken>('POST', '/tokens', { name }),
  revokeApiToken: (id: string) => request<void>('DELETE', `/tokens/${enc(id)}`),

  xdccStatus: () => request<XdccStatus>('GET', '/xdcc/status'),
  xdccSearch: (query: string) => request<XdccSearch>('GET', `/xdcc/search?query=${enc(query)}`),
  ircIdentity: () => request<IrcIdentity>('GET', '/xdcc/identity'),
  saveIrcIdentity: (req: IrcIdentityRequest) => request<IrcIdentity>('PUT', '/xdcc/identity', req),
  clearIrcIdentity: () => request<void>('DELETE', '/xdcc/identity'),
  ircNetworks: () => request<IrcNetwork[]>('GET', '/xdcc/networks'),
  confirmIrcNetwork: (host: string, code: string) =>
    request<IrcNetwork>('POST', `/xdcc/networks/${enc(host)}/confirm`, { code }),
  forgetIrcNetwork: (host: string) => request<void>('DELETE', `/xdcc/networks/${enc(host)}`),

  system: () => request<SystemInfo>('GET', '/system'),
  settings: () => request<Settings>('GET', '/settings'),
  checkTools: () => request<ToolCheck[]>('POST', '/system/tools/check'),
};

export const EVENTS_URL = `${BASE}/events`;
