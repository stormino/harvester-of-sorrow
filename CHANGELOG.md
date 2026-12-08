# Changelog

What changed in each release of Harvester of Sorrow (HoS), newest first.
Versions follow [Semantic Versioning](https://semver.org): a major version can change how you use
HoS, a minor version adds features, a patch version only fixes things.

## 9.3.2 — 2026-12-08

### Fixed
- Mega downloads use Megatron 1.0.2: a broken chunk transfer resumes where it stopped instead of starting the
  chunk over, and the last slow proxy is kept rather than dropped. File data still comes over plain HTTP as
  before (it is encrypted either way); `MEGA_HTTPS=true` switches to HTTPS.

## 9.3.1 — 2026-12-08

### Fixed
- An upload could start over by itself partway through (and leave the lost part on disk): checking the list of
  uploads while a chunk was being saved could wipe the upload's record. Files you already placed are fine.
- Leftovers of such lost uploads are now cleaned up after `UPLOAD_EXPIRY_HOURS`, and finished uploads you haven't
  placed are kept for `UPLOAD_READY_EXPIRY_DAYS` as intended (the upload library's own cleanup dropped them after
  `UPLOAD_EXPIRY_HOURS`).

## 9.3.0 — 2026-12-08

Add your own files: upload a movie or an episode from your computer, or drop it in a folder, and HoS
puts it in the library with the same naming as everything else.

### New
- **Upload** button on Downloads (or drop files anywhere on the page): files go up in chunks with a progress bar,
  can be paused, and resume where they stopped after a dropped connection (pick the same file again after a
  reload). When they're up, the same review as for links opens (title, TMDB match, season and episode) and they
  are placed in the library, showing up in Downloads like any other task. Subtitles picked with a video go with it.
- **Ready to place**: uploads you haven't placed yet and files in the drop folder wait on Downloads; tick some and
  press Place.
- Uploads use the standard tus protocol, so any tus client works with the API too.
- **One-shot uploads** for scripts: say what the file is when the upload starts (TMDB id or title, and season and
  episode for TV) and it is placed as soon as the last byte arrives.
- **API tokens** for scripts (Settings → API Tokens): create and revoke personal tokens, and use them on a
  separate host name (`API_HOST`) that has no login page in front. A token acts as you,
  only reaches the API, and can't create more tokens.
- **`hos-upload` script** (`scripts/hos-upload`): uploads a movie or an episode with curl, with its subtitles,
  and picks up where it stopped if the connection drops.
- **Drop folder** (`INBOX_PATH`, off by default): videos, subtitles and archives copied there (over SMB, scp…)
  are offered for review like uploads.
- Uploads wait on the library's disk (`UPLOAD_PATH`), so placing one is a rename, not a copy. Unfinished uploads
  are deleted after a day, finished ones nobody placed after a week (`UPLOAD_EXPIRY_HOURS`,
  `UPLOAD_READY_EXPIRY_DAYS`).

### Changed
- Subtitles next to a video (same name plus a language, like `Movie.ita.srt`) are placed with it, renamed to
  match, for links too. Before, they were listed as separate files.

## 9.2.1 — 2026-12-05

### Fixed
- Titles saved from For you before 9.1.0 stayed "Not available yet" until the next morning's check, which then
  announced them as newly available. HoS now looks up, when it starts, every saved title that was never checked.

## 9.2.0 — 2026-12-05

Every title you open to decide about (For you, Calendar, Watchlist) now opens the same panel, straight away:
where it is, what it's about, who's in it, and a button to the search page to download it.

### Changed
- **For you** and the **Calendar** open the same panel as the watchlist: where the title is (VixSrc, or what
  your watchlist knows), plot, facts and cast from TMDB, and a **Search to download** button. Opening a
  suggestion no longer waits for a search of every source: the panel is ready in under a second.
- In the Calendar, a show you monitor says whether the episode is already in your library or when it airs
  (it downloads by itself), with **Open in Library**, which opens the Library filtered to that show.
- On phones, the buttons at the top of a title's panel (trailer, watchlist, more/less like this…) sit below the
  poster across the whole width, instead of one per line in a narrow column.

## 9.1.0 — 2026-12-05

The watchlist panel is now about deciding what to watch: where a title is, its plot, facts and cast. Downloading
happens from the search page.

### New
- The watchlist panel tells you more about the title, as TMDB does: tagline, the full plot, release date
  and runtime (or years, seasons and episodes), genres, director or creators, writers, network, countries,
  original title and language, and the main cast with photos and characters.

### Changed
- Watchlist: a saved title's panel no longer searches every source to show download options. It says where the
  title is (e.g. "Available on VixSrc · RaiPlay"), and **Search to download** opens the search page on it. The
  card's button, now **Find it**, goes straight there.
- The watchlist bookmark turns on the moment you tap it, instead of after the server answers.

### Fixed
- Titles saved from For you were always marked "Not available yet", even when VixSrc had them, and the next
  morning's check then announced them as newly available. HoS now looks a title up as soon as you save it from
  For you, and only shows "Not available yet" when no source has it.

## 9.0.0 — 2026-12-02

HoS now helps you decide what to watch and keeps you posted: scores from five sites, critics' picks, MDBList
lists, a calendar of what's coming, Italian dubs swapped in when they come out, and push notifications.

### New
- **More scores in the title details**: IMDb, Metacritic and Letterboxd next to Rotten Tomatoes, plus the
  suggested minimum age and the awards a title won. Scores you already had fill in again by themselves.
- **Push notifications** (Settings › Notifications), through the free ntfy app: a download finished or failed, a
  watchlist title can now be downloaded, an episode got its Italian dub, your lists added titles to the watchlist. Each
  user turns them on, picks what to hear about, and subscribes to their own random topic; several at once come as one
  message, and quiet hours hold them until morning. Set `PUBLIC_URL` so tapping one opens HoS.
- **Calendar** (in the menu): new episodes of your monitored shows and of the shows on your watchlist, with
  their air time (from TVmaze), premieres and finales, and what's already in the library; plus when the films on your
  watchlist come out digitally and in cinemas (Italian dates first). Last week is one tap away.
- **Episodes get their Italian dub later**: when an episode of a monitored show is on disk without Italian audio
  (Phony, downloaded in English after the 7-day wait), HoS keeps checking for up to 90 days
  (`MONITORING_DUB_UPGRADE_DAYS`). As soon as VixSrc has the Italian version, it downloads the episode again and
  removes the English-only file. The Library shows which episodes are waiting ("dub pending: S01E01–E08").
- **MDBList lists in For you**: the new **Lists** button finds lists on MDBList (search by name, or pick among
  your own and the most liked, like "Latest TV Shows" or "Italian Trending") and adds each as a row. A list can
  also send the titles that join it later to your watchlist: they're checked every morning (up to 10 a day per
  list) and marked when they can be downloaded.
- **Critics' picks** in For you: titles close to your taste that critics loved (Tomatometer 90%+ or Metascore 80+),
  each with its scores as the reason.
- **Hidden gems are judged by critics** now: little-known titles with 85%+ from critics, not just a high TMDB
  rating from a few hundred fans.
- **Weaker suggestions are dropped**: titles that critics and audiences both rated poorly (MDBList score under 55,
  or critics under 40%) no longer show up, and critics' and audience scores count in the ranking.
- Scores now come in batches of up to 200 titles, so a full For you page costs MDBList about 2 requests instead
  of about 150, and the free plan's 1,000 a day is no longer a limit in practice.

### Fixed
- A score that MDBList loses for a while (it happened to The Matrix's Tomatometer) no longer disappears from HoS:
  the last known one is kept until MDBList has it again.

## 8.3.0 — 2026-12-01

### New
- **Rotten Tomatoes scores** on every card (For you, search, watchlist) and in the title details, next to the TMDB
  rating: a red tomato from 60% (fresh), a green splat below. The details also show the audience score.
  Set `MDBLIST_API_KEY` (a free [MDBList](https://mdblist.com) key) to turn it on. Scores fill in a few seconds after a
  title first shows up, then come straight from HoS's own cache.

## 8.2.1 — 2026-12-01

### Fixed
- A title opened from For you or the watchlist no longer flickers when the download sources come in: the panel
  stays open and just switches to the first source, unless you already picked a tab.

## 8.2.0 — 2026-11-29

### New
- **Less like this.** A thumbs-down next to the thumbs-up on every suggestion: it takes the title off the list
  and steers future suggestions away from similar titles, more strongly than "Not interested" (which now just
  means "not this one").

### Changed
- Opening a title from For you no longer searches XDCC straight away: it shows what VixSrc and RaiPlay have,
  with a **Search XDCC** button that opens the search page already filled in.

## 8.1.0 — 2026-11-29

### New
- **For you, redesigned.** A big featured title at the top (it changes every few seconds) with its backdrop,
  why it was picked, and Get it / Watchlist / more like this / seen it / not for me. Below it, a Top 10 with big
  numbers, then rows of posters that slide sideways with no scrollbar: arrows appear at the edges when you point
  at a row, and pointing at a poster grows it and shows its rating, the reason and the buttons.
- On a phone the featured title is a poster card, and "More like this", "Seen it" and "Not for me" are in the
  panel that opens when you tap a title.

## 8.0.0 — 2026-11-29

### New
- **For you: suggestions that help you discover.** A new tab with rows of films and shows picked for you:
  top picks, "Because you watched…", "More from <director or creator>", recurring themes, hidden gems
  (highly rated but little known), acclaimed titles in languages you rarely watch, film collections to
  complete, and what is coming soon. Every title says why it is there, shows whether it can be downloaded
  right away ("Ready"), and opens the usual title panel to download it or save it.
- **It learns from you.** It uses your watchlist, the titles you open from Search, the library and, with
  `JELLYFIN_URL` and `JELLYFIN_API_KEY`, what you actually watched and loved in Jellyfin. 👍 "More like this",
  "Seen it" and ✕ "Not interested" on each title count from the next refresh. Titles you already know are
  never suggested. Suggestions are per user and refresh every night (`SUGGESTIONS_CRON`) or on demand.
- On the phone, the tab bar now has **For you** in place of **Settings**, which is still in the menu.

## 7.8.1 — 2026-11-28

### Fixed
- **XDCC no longer downloads the wrong file when a bot renumbers its packs.** Bots reorder their pack
  lists, so a search result can point to a pack number that now holds another file (asking TS-HDTV for
  Slow Horses got Private Eyes). HoS now checks the file name the bot announces and offers. When it does
  not match, HoS cancels with the bot, looks the file up again, and asks the same bot for its new pack
  number. If the file is gone, it moves on to the other bots.

## 7.8.0 — 2026-11-28

### New
- **XDCC from bots that only offer passive DCC.** Some bots cannot accept connections and ask the
  downloader to listen instead ("offers passive DCC only"). HoS now does: set `XDCC_PASSIVE_PORTS` (for
  example `42010-42011`, one port per download at the same time) and publish those ports in Docker. HoS
  listens only while a bot is about to send, and accepts one connection per port.
- **The router port opens by itself (UPnP).** With `XDCC_UPNP_LAN_IP` (the HoS machine's LAN address) and
  `XDCC_UPNP_URL` (the router's UPnP address), HoS asks the router to forward the port just before the bot
  connects and removes the forward right after, so nothing stays open. HoS also gets its public IP from
  the router. Without UPnP, forward the ports on the router by hand.

### Fixed
- **Subtitle languages are listed in the same order as audio.** They were sorted by name, so a title with
  Italian and English audio showed `it en` for audio but `en it` for subtitles.

## 7.7.1 — 2026-11-28

### Fixed
- **XDCC on SceneP2P connects again.** irc.scenep2p.net points to seven servers, and six of them no longer
  accept plain IRC on port 6667, so most downloads failed with "Connect timed out". HoS now connects with
  TLS on port 6697 first (encrypted, with the server's certificate checked), and tries every server of a
  network in turn before giving up. Plain IRC is still used where TLS is not offered (`XDCC_IRC_TLS=false`
  turns TLS off).

## 7.7.0 — 2026-11-28

### New
- **Clear the search with one click.** An × in the search box empties it and the results, back to the
  recent searches. The Library filter has one too.

### Fixed
- **Registering the IRC nick works on SceneP2P.** Its NickServ only registers a nick that has been in use
  for 30 seconds, and HoS asked right after switching to it, so the download failed with "You must have
  been using this nick for at least 30 seconds to register". HoS now waits as long as NickServ asks
  (up to 2 minutes) and registers again, then joins the channel.

## 7.6.0 — 2026-11-28

### New
- **XDCC from channels that need a registered nick.** Some channels, such as #THE.SOURCE on SceneP2P,
  only let registered users in, so the download stopped at "You need a registered nick to join that
  channel". The new **Settings › IRC Account** section takes a nick and password. HoS stays anonymous
  as before, and only when a channel asks for a registered nick does it switch to yours, log in and
  join again, without dropping other downloads on that network. It remembers those networks and logs in
  there straight away next time.
- **HoS can register the nick for you.** Turn on "Register the nick automatically" and give an e-mail.
  If a network then mails a code to confirm it, the network shows "waiting for the e-mail code" in
  Settings with a box to paste it.
- Settings lists each network with the nick in use and whether it is logged in. When the channel still
  refuses, the download's error says why (wrong password, nick not registered, code not confirmed yet).

## 7.5.1 — 2026-11-26

### Fixed
- **VixSrc downloads work again.** VixSrc now refuses the Full HD playlist unless the video page allows
  it, and HoS always asked for Full HD, so every download failed at once ("Video track download
  failed"). HoS now asks for Full HD only when VixSrc offers it.

## 7.5.0 — 2026-11-24

### New
- **Films not out yet can be saved to the watchlist.** A title still in cinemas, or just out but not on
  VixSrc yet, used to be missing from the search: *Se domani non torno* found nothing at all. Now it is
  shown with "Not available yet" (or "Out 15 Dec 2026" before its release date) and can be saved.
  Only recent and upcoming titles are shown this way.
- **The watchlist tells you when a saved title can be downloaded.** Every morning at 07:00 HoS looks for
  the saved titles nothing could download yet, on VixSrc, RaiPlay and XDCC (by each of the title's names).
  When one turns up it gets an **Available for download** badge, and the Watchlist tab shows how many
  in green. "Find it" opens the search on the title, with the search box filled in. "Check N waiting
  now" runs the check at any time. Set the time with `WATCHLIST_CHECK_CRON`.

### Fixed
- **RaiPlay results match the search.** RaiPlay's own search is loose: "Se domani non torno" returned 27
  titles such as *A domani* and *Il Grande Torino*. Now only titles with every word of the search are
  kept (the last word can be cut short, so "montalb" still finds *Il commissario Montalbano*), and
  searches are faster since the others are no longer looked up.
- **XDCC search by a title's other name works with punctuation.** xdcc.eu finds nothing for
  "Dune - Parte due" or "Dune: Part Two", so the search by the Italian or English name (7.4.0) often came
  back empty. Punctuation and accents are now left out of XDCC searches.

## 7.4.1 — 2026-11-21

### Changed
- **A title's Italian name is shown under its title**, on the result card and in the title panel
  (e.g. *Curious George* / Curioso come George), instead of as an extra entry in the status row.
  The xdcc.eu count includes the packs found by the other names.
- **The PW Search Engine is off and no longer listed.** Its server still refuses HoS; set
  `XDCC_PW_ENABLED=true` to turn it back on once access is enabled.

## 7.4.0 — 2026-11-21

### New
- **XDCC is searched by a title's Italian and English names.** XDCC files are named in the language
  of the release, so "Curioso come George" only found the Italian files and "Curious George" only the
  English ones. Now the search also looks XDCC up by the other name of the first results (up to two
  extra names) and merges what it finds: either name finds both. The extra names appear in the status
  row under the search box, e.g. ✓ "Curious George" 15.
- Search results match a title's Italian name too, so an Italian search ranks the right titles first.

## 7.3.2 — 2026-11-21

### Fixed
- **XDCC no longer mixes a film with a show of the same name.** *Curious George* (2006) is both a film
  and a TV show: the film's releases were listed under the show because two loose episodes were on
  XDCC too. Now the film's releases go to the film and only the episodes (and season packs) to the show.
- **When XDCC has only a few episodes of a show, the panel says so**, e.g. "XDCC has only 2 single
  episodes of this show (S15E11, S15E13). The whole show is on VixSrc."
- **Games, software, music and books are left out of XDCC results** (e.g. the *Curious George* game,
  `REPACK-RELOADED.tar`).
- XDCC release names no longer start with the bot's network (`[ irc.coreirc.net ] …`).

## 7.3.1 — 2026-11-21

### Fixed
- **Search results stay when you switch pages.** Going to Downloads, Watchlist, Library or Settings and
  back to Search shows your last search again (with its Films/Shows filter) instead of an empty page.
  Results are kept for 30 minutes, so they appear instantly; press Search to look them up again.
  The HoS logo still opens an empty search.

## 7.3.0 — 2026-11-20

### New
- **Watchlist**: save titles for later and decide calmly whether to watch them.
  - A bookmark on every search result saves the title (tap it again to remove it); a toast offers Undo.
  - The new **Watchlist** page (in the menu, with a count) shows each saved title with its poster,
    plot, rating and when you saved it, filterable by films and shows.
  - Clicking a title, or "Download…", opens the usual title panel. It looks the title up again, so it
    shows where you can download it *now* (VixSrc, RaiPlay, XDCC), even if that changed since you saved it.
  - Each person has their own watchlist (from the Authelia login).
- **Watch trailer**: the title panel and the watchlist link to the title's trailer on YouTube (from
  TMDB), in Italian when there is one.

### Fixed
- On narrow screens the header shows "HoS" instead of hiding or squeezing the full name.

## 7.2.0 — 2026-11-20

### New
- **The download panel shows what a title really has.** Before you download, HoS reads the title's
  track list on VixSrc (for a show: its first episode) and offers only the audio languages, subtitles
  and qualities that exist. Italian is preselected when the title has it, otherwise the language it
  does have (e.g. English only for *Being Erica*).
- **Subtitles are chosen separately from audio.** The panel has its own subtitle row: your language
  and the audio languages first, the others behind "+N more".
- **New episodes wait for the Italian dub.** VixSrc often publishes a new episode in English a few days
  before the Italian audio. Monitoring now waits for Italian instead of downloading the English-only
  version, and downloads the episode anyway once it is 7 days old (`MONITORING_LANGUAGE_WAIT_DAYS`).
  Later episodes of the same show wait with it, so none is skipped.
- **Monitoring runs overnight**, at 03:00 and 06:00, instead of every hour (`MONITORING_CRON`).
  "Check now" in the library still checks a show at any time.

### Changed
- **New downloads are saved as `.mkv` instead of `.mp4`.** Only Matroska keeps track names and the
  "forced" flag, so players like Jellyfin now show every track properly:
  - audio and subtitles carry their language and a name ("Italian", "English", "Italian (Forced)");
  - only the Italian audio is the default track (before, every audio track was "default");
  - subtitles start switched off, except forced ones in the audio language (they only translate
    foreign-language lines and on-screen text);
  - audio built into the video (titles with a single language) is labelled too, instead of "not specified".

  Files already in the library stay as they are.
- The Settings page shows the monitoring schedule in words and the language wait.
- `MONITORING_INTERVAL_MS` is replaced by `MONITORING_CRON`.

### Fixed
- Quality "worst" downloaded the best quality.
- Subtitles in Spanish, German, French, Chinese, Japanese and other languages whose codes differ
  between standards ("es" vs "spa") were never downloaded when requested.
- Forced Italian subtitles were skipped on episodes where VixSrc labels them `forced-ita` instead of
  `ita-forced`.

## 7.1.0 — 2026-11-19

### Fixed
- Search found only titles with Italian audio on VixSrc. Titles VixSrc serves only in their original
  language (e.g. *Being Erica*) now appear too.

## 7.0.0 — 2026-11-17

### Changed
- **Unified search**: one search box for VixSrc, RaiPlay and XDCC, with results grouped per title.
  The separate XDCC page is gone.
- A title opens in a side panel (full screen on mobile), with one tab per source; the tabs stay
  visible even with long release lists.

## 6.0.0 — 2026-11-16

### New
- **XDCC downloads** over IRC: search through xdcc.eu (primary) and the PW Search Engine, results grouped
  by title with release quality and posters, and automatic fallback to another bot.

### Changed
- A friendly error page replaces raw stack traces.

## 5.4.0 — 2026-11-16

### New
- Archives downloaded from links (zip, rar, 7z, multi-part) are unpacked into the library.

### Fixed
- The Docker build retries Maven Central longer when rate limited.

## 5.3.1 — 2026-11-16

### Changed
- Upgraded to Spring Boot 4.1.

## 5.3.0 — 2026-11-16

### New
- **Download from a link**: Mega files and folders, and direct HTTP files.

### Changed
- Upgraded OkHttp to 5.5.1.

## 5.2.1 — 2026-11-15

### Fixed
- The library counts episodes in any video format, also outside season folders.

## 5.2.0 — 2026-11-15

### New
- The library hides shows that have ended, and scheduled checks skip them.

## 5.1.0 — 2026-11-15

### New
- Posters for RaiPlay search results.

## 5.0.1 — 2026-11-14

### Fixed
- Free disk space shows the media library's volume, not the temp folder's.

## 5.0.0 — 2026-11-14

### Changed
- **New web interface** (React) replacing the Vaadin one, with Search, Downloads, Library and
  Settings screens. See `docs/UPGRADING.md`.
- **REST API v1** under `/api/v1`, with live updates over Server-Sent Events and readable errors.
  The old `/api/...` endpoints are removed.
- One line per request in the log.

### Fixed
- Cancelled downloads stay cancelled and their temporary files are removed.
- VixSrc search shows only titles VixSrc can play.
- VixSrc downloads failing on the embed page.

## 4.2.0 — 2026-06-28

### New
- API documentation with Swagger UI.

## 4.1.0 — 2026-06-28

### New
- REST endpoints for the library and monitoring.

### Fixed
- VixSrc availability checks use the Italian catalogue consistently.

## 4.0.0 — 2026-06-21

### Changed
- **Renamed to Harvester of Sorrow (HoS)** (was VixSrc Downloader): new name, configuration
  namespace `hos` and theme.

## 3.0.1 — 2026-06-14

### Fixed
- Cancelling a download now stops its segment downloads.

## 3.0.0 — 2026-06-14

### New
- **TV library and episode monitoring**: HoS checks your shows and downloads new episodes, only those
  after the latest one you have. Monitoring stops if the show's folder is deleted.
- Title filter in the library.

### Fixed
- Episode lists only show episodes VixSrc really has.

## 2.1.0 — 2026-06-01

### New
- Choose several seasons and episodes at once when downloading a show.

## 2.0.2 — 2026-05-13

### Fixed
- Episode names in file names for single episodes and non-TMDB sources.

## 2.0.1 — 2026-05-11

### Changed
- Removed the "include audio description" option.

## 2.0.0 — 2026-05-11

### New
- **RaiPlay** as a second source: search, shows with all their seasons, `.srt` subtitles, login
  with your RaiPlay account.

### Changed
- Tracks to download are taken from the title's real track list.

### Fixed
- VixSrc availability checks.

## 1.2.1 — 2026-04-26

### Fixed
- Docker image issues.

## 1.2.0 — 2026-04-15

### Fixed
- Download fixes.

## 1.1.1 — 2026-04-14

### Changed
- Docker Compose update.

## 1.1.0 — 2026-04-14

### New
- The download queue is saved in a database (SQLite) and survives restarts.

## 1.0.3 — 2026-03-22

### Fixed
- `rsync` missing from the Docker image.

## 1.0.2 — 2026-03-21

### New
- Finished files are copied to the library with retries and checksum verification.

## 1.0.1 — 2026-03-21

### New
- The app shows its version.

## 1.0.0 — 2026-02-01

First release.
- Search movies and shows (TMDB) and download them from VixSrc, with audio and subtitle tracks.
- Whole shows in one go, separate folders for movies and shows.
- Fast downloads: segments in parallel, with retries.
- Download queue with progress, sizes and a "clear completed" button.
- Free disk space, Docker image published by GitHub Actions.
