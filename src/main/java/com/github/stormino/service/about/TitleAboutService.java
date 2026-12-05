package com.github.stormino.service.about;

import com.github.stormino.config.AppProperties;
import com.github.stormino.model.DownloadTask.ContentType;
import com.github.stormino.service.suggest.TmdbCatalog;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Optional;

/** The details a title panel shows beyond the search result: from TMDB, cached for days. */
@Service
public class TitleAboutService {

    private final TmdbCatalog tmdb;

    @Autowired
    public TitleAboutService(AppProperties properties, ObjectMapper json) {
        this(new TmdbCatalog(new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(15)).build(), json, properties));
    }

    TitleAboutService(TmdbCatalog tmdb) {
        this.tmdb = tmdb;
    }

    public boolean available() {
        return tmdb.available();
    }

    public Optional<TitleAbout> about(ContentType type, int tmdbId) {
        return tmdb.about(type, tmdbId);
    }
}
