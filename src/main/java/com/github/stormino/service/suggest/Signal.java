package com.github.stormino.service.suggest;

import com.github.stormino.model.DownloadTask.ContentType;

import java.time.Duration;
import java.time.Instant;

/**
 * Something the user did with a title, as evidence of taste. Every titled signal also means "the
 * user knows this one": it is never suggested.
 *
 * @param strength 0..1 within its kind (how much of a show was watched); 1 for the rest
 * @param at       when it happened, or null when unknown
 */
public record Signal(ContentType type, int tmdbId, String title, Kind kind, double strength, Instant at) {

    public enum Kind {
        FAVOURITE(3.0, 365, "love"),
        LIKED(2.5, 180, "liked"),
        WATCHED(2.0, 240, "watched"),
        WATCHLIST(1.5, 120, "saved"),
        OPENED(0.8, 30, "looked at"),
        SEEN(0.6, 365, "have seen"),
        LIBRARY(0.4, 0, "have"),
        /** "Not interested": off the list, and a gentle push away from titles like it. */
        DISMISSED(-1.0, 365, "dismissed"),
        /** "Less like this": a strong push away from titles like it. */
        DISLIKED(-3.0, 365, "disliked");

        final double weight;
        final int halfLifeDays;
        /** "Because you <verb> X". */
        public final String verb;

        Kind(double weight, int halfLifeDays, String verb) {
            this.weight = weight;
            this.halfLifeDays = halfLifeDays;
            this.verb = verb;
        }
    }

    public String key() {
        return Candidate.key(type, tmdbId);
    }

    /**
     * Weight as evidence, fading with age to 40% of it: taste shifts, but what someone loved a
     * year ago still says something.
     */
    public double weight(Instant now) {
        double w = kind.weight * (kind == Kind.WATCHED && type == ContentType.TV ? 0.5 + strength : Math.max(strength, 0.1));
        if (at == null || kind.halfLifeDays == 0) {
            return w;
        }
        double days = Math.max(0, Duration.between(at, now).toHours() / 24.0);
        return w * (0.4 + 0.6 * Math.pow(0.5, days / kind.halfLifeDays));
    }
}
