package com.github.stormino.service.notify;

/**
 * Something to tell users about, published as a Spring event by the service where it happens.
 *
 * @param user  who it is for; null for everyone who wants this kind
 * @param link  where tapping it goes in HoS ("/downloads"), or null
 * @param image a picture to show with it (a poster URL), or null
 */
public record Notice(String user, Kind kind, String title, String body, String image, String link) {

    public enum Kind {
        /** A download finished. */
        DOWNLOADED,
        /** A download failed. */
        FAILED,
        /** A watchlist title can now be downloaded. */
        AVAILABLE,
        /** An episode was replaced by its dubbed version. */
        DUB,
        /** Followed lists added titles to the watchlist. */
        LISTS
    }
}
