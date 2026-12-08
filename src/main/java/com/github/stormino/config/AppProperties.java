package com.github.stormino.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

import org.springframework.util.unit.DataSize;

import java.util.List;

@Data
@Validated
@Configuration
@ConfigurationProperties(prefix = "hos")
public class AppProperties {

    private Download download = new Download();
    private Tmdb tmdb = new Tmdb();
    private Extractor extractor = new Extractor();
    private Monitoring monitoring = new Monitoring();
    private Watchlist watchlist = new Watchlist();
    private Suggestions suggestions = new Suggestions();
    private Jellyfin jellyfin = new Jellyfin();
    private Ratings ratings = new Ratings();
    private Notifications notifications = new Notifications();
    private Link link = new Link();
    private Upload upload = new Upload();
    private Api api = new Api();

    @Data
    public static class Download {
        @NotBlank
        private String moviesPath = "/downloads/movies";

        @NotBlank
        private String tvShowsPath = "/downloads/tvshows";

        @NotBlank
        private String tempPath = "/downloads/temp";

        @Min(1)
        private int parallelDownloads = 3;

        @Min(1)
        private int segmentConcurrency = 5;

        @NotBlank
        private String defaultQuality = "best";

        @NotBlank
        private String defaultLanguage = "en";

        public List<String> getDefaultLanguageList() {
            return List.of(defaultLanguage);
        }
    }

    @Data
    public static class Tmdb {
        private String apiKey;

        public boolean isConfigured() {
            return apiKey != null && !apiKey.isBlank();
        }
    }

    @Data
    public static class Monitoring {
        private boolean enabled = true;
        /**
         * When the automatic check runs (Spring cron: second minute hour day month weekday),
         * in the server's time zone. Default: 03:00 and 06:00, overnight.
         */
        @NotBlank
        private String cron = "0 0 3,6 * * *";
        /**
         * New episodes without audio in the default language are not downloaded until it
         * shows up (VixSrc often gets the Italian dub a few days after the original).
         * After this many days from the air date, the episode is downloaded anyway.
         */
        @Min(0)
        private int languageWaitDays = 7;
        /**
         * Episodes of monitored shows on disk without audio in the default language (downloaded after the wait,
         * or before) are checked for it at every monitoring run, for this many days from the file's date: when the
         * source gets it, the episode is downloaded again and replaces the old file. 0 turns it off.
         */
        @Min(0)
        private int dubUpgradeDays = 90;
    }

    @Data
    public static class Watchlist {
        /** Whether the daily check of waiting watchlist titles runs. */
        private boolean enabled = true;
        /** When it runs (Spring cron), in the server's time zone. Default: 07:00, after the monitoring check. */
        @NotBlank
        private String cron = "0 0 7 * * *";
    }

    @Data
    public static class Suggestions {
        /** Whether the nightly refresh of every user's suggestions runs (the tab still works without it). */
        private boolean enabled = true;
        /** When it runs (Spring cron), in the server's time zone. Default: 04:30. */
        @NotBlank
        private String cron = "0 30 4 * * *";
    }

    @Data
    public static class Jellyfin {
        /** Jellyfin's address as HoS sees it, e.g. http://jellyfin:8096. Empty: Jellyfin is not used. */
        private String url = "";
        /** API key (Jellyfin Dashboard › API Keys). */
        private String apiKey = "";
        /**
         * HoS user (Authelia's Remote-User) to Jellyfin user, "daniele=Daniele,anna=Anna". Users not
         * listed match a Jellyfin user of the same name, ignoring case.
         */
        private String users = "";

        public boolean isConfigured() {
            return url != null && !url.isBlank() && apiKey != null && !apiKey.isBlank();
        }
    }

    @Data
    public static class Ratings {
        /** MDBList API key (mdblist.com › Preferences): Rotten Tomatoes scores on cards. Empty: no scores. */
        private String apiKey = "";
        /** Lookups per day at most (MDBList's free plan allows 1,000). Answers are kept for weeks. */
        @Min(1)
        private int dailyLimit = 900;

        public boolean isConfigured() {
            return apiKey != null && !apiKey.isBlank();
        }
    }

    @Data
    public static class Extractor {
        @NotBlank
        private String baseUrl = "https://vixsrc.to";

        @Min(1)
        private int timeoutSeconds = 30;

        @NotBlank
        private String userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36";

        @Min(100)
        private long retryDelayMs = 2000;

        @Min(1)
        private int maxRetries = Integer.MAX_VALUE;

        @Min(1000)
        private long maxRetryDelayMs = 30000;

        @Min(1)
        private int retryBackoffMultiplier = 2;
    }

    /** Link downloads ("download from link"): one section per provider. */
    @Data
    public static class Api {
        /**
         * Host name(s) of the API endpoint for scripts (comma-separated, e.g. download-api.example.org).
         * Requests to it need a personal API token (Authorization: Bearer ...) and reach /api/v1 only;
         * the reverse proxy must not put the SSO login in front of it. Empty: no API host, tokens unused.
         */
        private String host = "";

        public java.util.Set<String> hosts() {
            java.util.Set<String> out = new java.util.HashSet<>();
            for (String h : host == null ? new String[0] : host.split(",")) {
                if (!h.isBlank()) {
                    out.add(h.strip().toLowerCase(java.util.Locale.ROOT));
                }
            }
            return out;
        }
    }

    @Data
    public static class Upload {
        /**
         * Where uploads are kept until they are placed in the library. Put it on the same disk as the
         * library, so placing a file is a rename instead of a copy.
         */
        @NotBlank
        private String path = "/downloads/.hos-uploads";
        /** Largest file accepted. */
        private DataSize maxSize = DataSize.ofGigabytes(200);
        /** Unfinished uploads untouched for this long are deleted. */
        @Min(1)
        private int expiryHours = 24;
        /** Finished uploads nobody queued are deleted after this many days. */
        @Min(1)
        private int readyExpiryDays = 7;
        /**
         * Drop folder: files put here (e.g. over SMB or scp) are offered for review like uploads.
         * Empty: no drop folder.
         */
        private String inboxPath = "";

        public boolean isInboxEnabled() {
            return inboxPath != null && !inboxPath.isBlank();
        }
    }

    @Data
    public static class Link {
        private Mega mega = new Mega();
        private Http http = new Http();
        private Xdcc xdcc = new Xdcc();

        @Data
        public static class Mega {
            private boolean enabled = true;
            /** Proxy pool cache: makes warm-ups after a restart take seconds instead of minutes. */
            private String cacheFile = "data/mega-proxy-cache.json";
            /** Range connections per file, each through a different proxy. */
            @Min(1)
            private int connections = 10;
            /** Mega files downloaded at the same time (each already uses {@link #connections}). */
            @Min(1)
            private int maxConcurrent = 1;
            /**
             * Warm the pool up at startup when Mega was used within this many hours (judged by
             * the cache file); 0 disables it. Otherwise it warms up on the first Mega link.
             */
            @Min(0)
            private int warmOnStartupHours = 72;
            /** Own proxies (scheme://[user:pass@]host:port). When set, public lists are not scraped. */
            private List<String> proxies = new java.util.ArrayList<>();
            /**
             * Fetch file data over HTTPS (Megatron's default since 1.0.2) instead of plain HTTP. Off in
             * HoS, as before 1.0.2 (Megatron's {@code --no-https}): the data is end-to-end encrypted and
             * MAC-checked either way, HTTPS only hides from the proxies which file is fetched.
             */
            private boolean httpsDownloads = false;
        }

        @Data
        public static class Http {
            private boolean enabled = true;
            @Min(1)
            private int maxConcurrent = 3;
        }

        /** XDCC over IRC, searched through the PW Search Engine pack lists. */
        @Data
        public static class Xdcc {
            private boolean enabled = true;
            /** Also search xdcc.eu (public XDCC search engine). */
            private boolean xdccEuEnabled = true;
            private String xdccEuUrl = "https://www.xdcc.eu/search.php";
            /** Also search the PW Search Engine (off until its authors enable access for HoS). */
            private boolean pwEnabled = false;
            /** PW Search Engine server (networks, channels, pack database). */
            private String pwBaseUrl = "http://www.pw-search-engine.wklm.it:8282";
            /**
             * Version sent as "HoS/<version>" after the browser User-Agent, as agreed with the PW
             * Search Engine authors. Empty: this HoS version.
             */
            private String userAgentVersion = "";
            /** Connect with TLS on port 6697 first, falling back to plain IRC on the link's port. */
            private boolean ircTls = true;
            /**
             * Ports HoS listens on for passive (reverse) DCC, e.g. "42010-42011" (one per concurrent
             * transfer). They must be published by Docker and forwarded by the router. Empty: off.
             */
            private String passivePorts = "";
            /** Public IPv4 address given to bots for passive DCC. Empty: found via {@link #publicIpUrl}. */
            private String passiveHost = "";
            /**
             * LAN address of the HoS machine. Set: HoS opens each passive DCC port on the router via
             * UPnP while it listens, and closes it right after. Empty: forward the ports by hand.
             */
            private String upnpLanIp = "";
            /**
             * The router's UPnP description URL, e.g. http://192.168.0.1:52869/gatedesc.xml. Empty:
             * found by multicast, which does not reach the router from a Docker bridge network.
             */
            private String upnpUrl = "";
            /** Plain-text service answering with the caller's public IPv4 address. */
            private String publicIpUrl = "https://api.ipify.org";
            /** Nick prefix; a random number is appended (HoS-12345). */
            private String nickPrefix = "HoS-";
            /**
             * Registered nick used where a channel needs one, until one is saved in Settings
             * (which then wins). Empty: none.
             */
            private String ircNick = "";
            private String ircPassword = "";
            /** E-mail for registering the nick where it is not registered yet. */
            private String ircEmail = "";
            /** Register the nick with NickServ where it is not registered yet (needs {@link #ircEmail}). */
            private boolean ircAutoRegister = false;
            /** XDCC files downloaded at the same time (bots usually give 1-2 slots per user). */
            @Min(1)
            private int maxConcurrent = 2;
            /** Seconds to wait for the bot to answer a request (offer or queue notice). */
            @Min(10)
            private int botReplyTimeoutSeconds = 120;
            /** Minutes a request may wait in a bot's queue before giving up. */
            @Min(1)
            private int queueTimeoutMinutes = 360;
            /** Close an IRC connection after this many idle minutes. */
            @Min(1)
            private int idleDisconnectMinutes = 10;
            /** Per list page, when searching. */
            @Min(1)
            private int searchTimeoutSeconds = 10;
            /** Local copy of the pack database, used when the server cannot be reached. */
            private String databaseCacheFile = "data/pw-database.db";
            /** Re-download the pack database after this many hours. */
            @Min(1)
            private int databaseRefreshHours = 24;
        }
    }

    @Data
    public static class Notifications {
        /** The ntfy server notifications go to (each user gets a random topic on it). */
        @NotBlank
        private String ntfyUrl = "https://ntfy.sh";
        /** Where users open HoS (e.g. https://download.example.org): tapping a notification goes there. Empty: no link. */
        private String publicUrl = "";
    }
}
