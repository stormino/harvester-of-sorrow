package com.github.stormino.service.suggest;

import java.util.List;

/**
 * Everything the taste profile uses about one title: what it is about (genres, keywords), who made
 * it, where it is from, and what TMDB recommends next to it.
 *
 * @param people       directors, creators and writers first, then the top-billed cast
 * @param collection   the film series it belongs to, or null
 */
public record TitleDetails(Candidate title, List<Feature> genres, List<Feature> keywords, List<Person> people,
                           Feature collection, List<Candidate> recommendations, List<Candidate> similar) {

    public record Feature(int id, String name) {
    }

    /** @param role "director", "creator", "writer" or "cast" */
    public record Person(int id, String name, String role) {

        public boolean maker() {
            return !role.equals("cast");
        }
    }
}
