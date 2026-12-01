package com.github.stormino.service.suggest;

import com.github.stormino.model.DownloadTask.ContentType;
import com.github.stormino.service.ratings.TitleRating;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static com.github.stormino.model.DownloadTask.ContentType.MOVIE;
import static com.github.stormino.model.DownloadTask.ContentType.TV;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SuggestionEngineTest {

    static final Instant NOW = Instant.parse("2026-11-28T12:00:00Z");
    static final LocalDate TODAY = LocalDate.parse("2026-11-28");

    /** A small TMDB: spy stories, one creator with many shows, and a romantic comedy corner. */
    static final class FakeTmdb extends TmdbCatalog {
        final Map<String, TitleDetails> details = new HashMap<>();
        final Map<Integer, List<Candidate>> work = new HashMap<>();
        final List<Map<String, String>> discovered = new ArrayList<>();

        FakeTmdb() {
            super(new OkHttpClient(), new ObjectMapper(), "http://tmdb.invalid/3/", "k");
        }

        @Override
        public Optional<TitleDetails> details(ContentType type, int tmdbId) {
            return Optional.ofNullable(details.get(Candidate.key(type, tmdbId)));
        }

        @Override
        public List<Candidate> work(TitleDetails.Person person) {
            return work.getOrDefault(person.id(), List.of());
        }

        @Override
        public List<Candidate> collection(int collectionId) {
            return List.of();
        }

        @Override
        public List<Candidate> discover(ContentType type, Map<String, String> params) {
            discovered.add(params);
            if (params.containsKey("with_original_language") && type == TV) {
                return List.of(c(TV, 900, "Borgen", List.of(18), "da", 9, 8.3, 900),
                        c(TV, 901, "The Killing", List.of(80), "da", 9, 7.9, 900),
                        c(TV, 902, "The Bridge", List.of(80), "sv", 9, 8.0, 900),
                        c(TV, 903, "Trapped", List.of(80), "is", 9, 7.8, 900));
            }
            return List.of();
        }

        void title(Candidate c, List<String> keywords, List<TitleDetails.Person> people, Candidate... recs) {
            List<TitleDetails.Feature> kw = keywords.stream().map(k -> new TitleDetails.Feature(k.hashCode() & 0xffff, k)).toList();
            List<TitleDetails.Feature> genres = c.genreIds().stream().map(g -> new TitleDetails.Feature(g, "g" + g)).toList();
            details.put(c.key(), new TitleDetails(c, genres, kw, people, null, List.of(recs), List.of()));
        }
    }

    static Candidate c(ContentType type, int id, String title, List<Integer> genres, String lang, double popularity,
                       double rating, int votes) {
        return new Candidate(type, id, title, title, 2020, "2020-01-01", "About " + title, "https://img/" + id + ".jpg", "https://img/b" + id + ".jpg",
                popularity, rating, votes, genres, lang, List.of("GB"));
    }

    static final TitleDetails.Person CREATOR = new TitleDetails.Person(100, "Will Smith", "creator");

    final FakeTmdb tmdb = new FakeTmdb();
    final Candidate slowHorses = c(TV, 1, "Slow Horses", List.of(80, 18), "en", 60, 8.1, 900);
    final Candidate tinker = c(MOVIE, 2, "Tinker Tailor Soldier Spy", List.of(53, 18), "en", 30, 7.1, 4000);
    final Candidate nightManager = c(TV, 3, "The Night Manager", List.of(80, 18), "en", 40, 7.8, 1200);
    final Candidate romcom = c(MOVIE, 50, "Wedding Season", List.of(10749, 35), "en", 50, 6.0, 800);
    final Candidate spyShow = c(TV, 10, "The Little Drummer Girl", List.of(80, 18), "en", 15, 7.4, 300);
    final Candidate weddingShow = c(TV, 11, "Wedding Bells", List.of(10749, 35), "en", 20, 6.6, 300);
    final Candidate spyFilm = c(MOVIE, 12, "The Spy Who Came in", List.of(53, 18), "en", 8, 7.6, 500);
    final Candidate weddingFilm = c(MOVIE, 13, "Another Wedding", List.of(10749, 35), "en", 25, 6.4, 900);

    {
        List<String> spy = List.of("spy", "cold war", "mi5");
        tmdb.title(slowHorses, spy, List.of(CREATOR), spyShow, weddingShow, nightManager,
                c(TV, 20, "Bodyguard", List.of(80, 18), "en", 30, 7.9, 1500),
                c(TV, 21, "The Day of the Jackal", List.of(80, 18), "en", 50, 7.7, 600),
                c(TV, 22, "Ripley", List.of(80, 18), "en", 25, 8.0, 700),
                c(TV, 23, "The Agency", List.of(80, 18), "en", 35, 7.2, 300));
        tmdb.title(tinker, spy, List.of(new TitleDetails.Person(200, "Tomas Alfredson", "director")), spyFilm, weddingFilm);
        tmdb.title(nightManager, spy, List.of(CREATOR));
        tmdb.title(romcom, List.of("wedding", "romance"), List.of());
        tmdb.title(spyShow, spy, List.of());
        tmdb.title(weddingShow, List.of("wedding", "romance"), List.of());
        tmdb.title(spyFilm, spy, List.of());
        tmdb.title(weddingFilm, List.of("wedding"), List.of());
        for (int id = 20; id <= 23; id++) {
            tmdb.title(c(TV, id, "Spy " + id, List.of(80, 18), "en", 30, 7.5, 500), spy, List.of());
        }
        tmdb.title(c(TV, 900, "Borgen", List.of(18), "da", 9, 8.3, 900), List.of("politics"), List.of());
        tmdb.title(c(TV, 901, "The Killing", List.of(80), "da", 9, 7.9, 900), List.of("murder"), List.of());
        tmdb.title(c(TV, 902, "The Bridge", List.of(80), "sv", 9, 8.0, 900), List.of("murder"), List.of());
        tmdb.title(c(TV, 903, "Trapped", List.of(80), "is", 9, 7.8, 900), List.of("murder"), List.of());
        List<Candidate> smith = new ArrayList<>();
        for (int id = 30; id < 35; id++) {
            Candidate w = c(TV, id, "Smith show " + id, List.of(80, 18), "en", 10, 7.3, 200);
            smith.add(w);
            tmdb.title(w, List.of("spy"), List.of(CREATOR));
        }
        smith.add(slowHorses);
        tmdb.work.put(100, smith);
    }

    List<Signal> signals() {
        return List.of(
                new Signal(TV, 1, "Slow Horses", Signal.Kind.WATCHED, 0.9, NOW.minus(Duration.ofDays(3))),
                new Signal(TV, 1, "Slow Horses", Signal.Kind.FAVOURITE, 1, NOW.minus(Duration.ofDays(3))),
                new Signal(MOVIE, 2, "Tinker Tailor Soldier Spy", Signal.Kind.WATCHED, 1, NOW.minus(Duration.ofDays(400))),
                new Signal(TV, 3, "The Night Manager", Signal.Kind.WATCHLIST, 1, NOW.minus(Duration.ofDays(10))),
                new Signal(MOVIE, 50, "Wedding Season", Signal.Kind.DISMISSED, 1, NOW));
    }

    Suggestions run() {
        return new SuggestionEngine(tmdb, (t, id) -> id == 10, Runnable::run).compute(signals(), NOW, TODAY);
    }

    Suggestions run(Map<String, TitleRating> critics) {
        return new SuggestionEngine(tmdb, (t, id) -> id == 10, Runnable::run, keys -> critics).compute(signals(), NOW, TODAY);
    }

    static TitleRating rt(Integer tomatometer, Integer metacritic, Integer score) {
        return new TitleRating(tomatometer, null, null, 20_000, metacritic, null, score, null, null);
    }

    static Optional<Suggestions.Item> find(Suggestions s, String key) {
        return all(s).stream().filter(i -> i.titleKey().equals(key)).findFirst();
    }

    @Test
    void dropsWhatCriticsAndAudiencesFoundWeak() {
        assertTrue(find(run(), "TV:20").isPresent() && find(run(), "TV:21").isPresent(), "both suggested without scores");
        Suggestions s = run(Map.of("TV:20", rt(null, null, 45), "TV:21", rt(30, null, null), "TV:22", rt(30, null, 70)));
        assertTrue(find(s, "TV:20").isEmpty(), "combined score under 55");
        assertTrue(find(s, "TV:21").isEmpty(), "critics under 40%");
        assertTrue(find(s, "TV:22").isPresent(), "panned by critics, but liked overall");
    }

    @Test
    void criticsDecideWhatIsAHiddenGem() {
        Suggestions before = run();
        assertTrue(find(before, "TV:900").orElseThrow().tags().contains("Hidden gem"), "TMDB rating alone");
        Suggestions s = run(Map.of("TV:900", rt(70, null, 75), "TV:902", rt(100, 88, 85)));
        assertFalse(find(s, "TV:900").orElseThrow().tags().contains("Hidden gem"), "critics only liked it");
        assertTrue(find(s, "TV:902").orElseThrow().tags().contains("Hidden gem"));
    }

    @Test
    void criticsPicksAreAcclaimedTitlesCloseToTheTaste() {
        Map<String, TitleRating> critics = new HashMap<>();
        for (String k : List.of("TV:10", "TV:20", "TV:21", "TV:22", "TV:23", "MOVIE:12", "TV:30", "TV:31", "TV:32", "TV:33", "TV:34")) {
            critics.put(k, rt(96, 84, 80));
        }
        Suggestions s = run(critics);
        Suggestions.Row row = s.rows().stream().filter(r -> r.kind().equals("CRITICS")).findFirst().orElseThrow(
                () -> new AssertionError("no Critics' picks in " + s.rows().stream().map(Suggestions.Row::id).toList()));
        assertEquals("Critics' picks", row.title());
        assertTrue(row.items().size() >= 4);
        row.items().forEach(i -> assertEquals("Tomatometer 96% · Metascore 84", i.reason()));
    }

    @Test
    void criticsScoresAndAcclaim() {
        assertEquals(0.9, SuggestionEngine.critics(rt(96, 84, null)));
        assertEquals(0.6, SuggestionEngine.critics(rt(60, null, null)));
        assertEquals(null, SuggestionEngine.critics(rt(null, null, 80)));
        assertTrue(SuggestionEngine.acclaimed(rt(92, null, null)));
        assertFalse(SuggestionEngine.acclaimed(rt(92, 60, null)), "the Metascore disagrees");
        assertTrue(SuggestionEngine.acclaimed(rt(null, 81, null)));
        assertTrue(SuggestionEngine.blend(0.5, rt(95, 90, 88)) > 0.5);
        assertTrue(SuggestionEngine.blend(0.5, rt(20, 30, 50)) < 0.3);
    }

    static List<Suggestions.Item> all(Suggestions s) {
        return s.rows().stream().flatMap(r -> r.items().stream()).toList();
    }

    @Test
    void neverSuggestsWhatTheUserKnows() {
        Set<String> keys = all(run()).stream().map(Suggestions.Item::titleKey).collect(Collectors.toSet());
        assertFalse(keys.isEmpty());
        for (String known : List.of("TV:1", "MOVIE:2", "TV:3", "MOVIE:50")) {
            assertFalse(keys.contains(known), known + " is known");
        }
    }

    @Test
    void eachTitleOnce() {
        List<String> keys = all(run()).stream().map(Suggestions.Item::titleKey).toList();
        assertEquals(new HashSet<>(keys).size(), keys.size(), keys.toString());
    }

    @Test
    void topPicksLeadWithTheTasteAndLeaveTheDismissedKindBehind() {
        Suggestions s = run();
        Suggestions.Row top = s.rows().get(0);
        assertEquals("TOP", top.kind());
        List<String> titles = top.items().stream().map(Suggestions.Item::title).toList();
        int spy = titles.indexOf("The Little Drummer Girl");
        int wedding = titles.indexOf("Wedding Bells");
        assertTrue(spy >= 0, titles.toString());
        assertTrue(wedding == -1 || wedding > spy, titles.toString());
        assertTrue(top.items().stream().anyMatch(i -> i.reason() != null && !i.reason().isBlank()));
    }

    @Test
    void rowsForTheStrongestTitleAndTheRecurringCreator() {
        List<String> rowTitles = run().rows().stream().map(Suggestions.Row::title).toList();
        assertTrue(rowTitles.contains("More from Will Smith"), rowTitles.toString());
        Suggestions.Row person = run().rows().stream().filter(r -> r.kind().equals("PERSON")).findFirst().orElseThrow();
        assertEquals("Creator of Slow Horses and The Night Manager", person.subtitle());
    }

    @Test
    void looksOutsideTheBubble() {
        Suggestions s = run();
        assertTrue(tmdb.discovered.stream().anyMatch(p -> p.containsKey("with_original_language")));
        Suggestions.Row bubble = s.rows().stream().filter(r -> r.kind().equals("BUBBLE")).findFirst().orElseThrow();
        assertTrue(bubble.items().stream().anyMatch(i -> i.title().equals("Borgen") && i.tags().contains("Danish")));
    }

    @Test
    void marksWhatVixSrcHas() {
        Suggestions.Item drummer = all(run()).stream().filter(i -> i.tmdbId() == 10).findFirst().orElseThrow();
        assertTrue(drummer.onVixSrc());
    }

    @Test
    void nothingToGoOnGivesNoRows() {
        Suggestions s = new SuggestionEngine(tmdb, (t, id) -> false, Runnable::run).compute(List.of(), NOW, TODAY);
        assertTrue(s.rows().isEmpty());
    }

    @Test
    void signalsFadeButNotAway() {
        Signal fresh = new Signal(MOVIE, 1, "x", Signal.Kind.WATCHED, 1, NOW);
        Signal old = new Signal(MOVIE, 1, "x", Signal.Kind.WATCHED, 1, NOW.minus(Duration.ofDays(3000)));
        assertEquals(2.0, fresh.weight(NOW), 1e-6);
        assertEquals(0.8, old.weight(NOW), 1e-3);
        Signal halfShow = new Signal(TV, 1, "x", Signal.Kind.WATCHED, 0.5, null);
        assertEquals(2.0, halfShow.weight(NOW), 1e-6);
    }

    @Test
    void ratingsWithFewVotesCountLess() {
        Candidate fewVotes = c(MOVIE, 1, "a", List.of(), "en", 1, 9.5, 3);
        Candidate manyVotes = c(MOVIE, 2, "b", List.of(), "en", 1, 8.5, 5000);
        assertTrue(SuggestionEngine.quality(manyVotes) > SuggestionEngine.quality(fewVotes));
        assertTrue(SuggestionEngine.novelty(c(MOVIE, 3, "c", List.of(), "en", 2, 7, 100))
                > SuggestionEngine.novelty(c(MOVIE, 4, "d", List.of(), "en", 300, 7, 100)));
    }

    @Test
    void aDislikeOutweighsEverythingElseAboutATitle() {
        Map<String, SuggestionEngine.Known> known = SuggestionEngine.merge(List.of(
                new Signal(TV, 7, "Show", Signal.Kind.WATCHED, 1, NOW),
                new Signal(TV, 7, "Show", Signal.Kind.DISLIKED, 1, NOW),
                new Signal(TV, 8, "Other", Signal.Kind.DISMISSED, 1, NOW)), NOW);
        assertEquals(Signal.Kind.DISLIKED.weight, known.get("TV:7").weight());
        assertTrue(known.get("TV:7").weight() < known.get("TV:8").weight());
        assertTrue(known.get("TV:8").weight() < 0);
    }

    @Test
    void feedbackEditsTheKeptSuggestions() {
        Suggestions s = run();
        String key = s.rows().get(0).items().get(0).titleKey();
        Suggestions dismissed = SuggestionService.edit(s, key, SuggestionStore.Verdict.DISMISS);
        assertTrue(all(dismissed).stream().noneMatch(i -> i.titleKey().equals(key)));
        assertTrue(all(SuggestionService.edit(s, key, SuggestionStore.Verdict.DISLIKE)).stream()
                .noneMatch(i -> i.titleKey().equals(key)));
        Suggestions liked = SuggestionService.edit(s, key, SuggestionStore.Verdict.LIKE);
        assertTrue(all(liked).stream().filter(i -> i.titleKey().equals(key)).allMatch(Suggestions.Item::liked));
        assertFalse(all(SuggestionService.edit(liked, key, null)).stream().anyMatch(Suggestions.Item::liked));
    }
}
