package com.github.stormino.service.link.xdcc;

import com.github.stormino.service.link.LinkException;

/**
 * The bot holds a different file under the requested pack number: its pack list was renumbered
 * since the search index saw it.
 */
final class PackMovedException extends LinkException {

    private final String offered;

    PackMovedException(String bot, int pack, String expected, String offered) {
        super(bot + " pack #" + pack + " is now " + offered + ", not " + expected + " (pack list out of date)");
        this.offered = offered;
    }

    String offered() {
        return offered;
    }
}
