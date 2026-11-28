package com.github.stormino.service.suggest;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every night, works out every user's suggestions again (new watches, new titles on TMDB). */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "hos.suggestions.enabled", havingValue = "true", matchIfMissing = true)
public class SuggestionScheduler {

    private final SuggestionService suggestions;

    @Scheduled(cron = "${hos.suggestions.cron:0 30 4 * * *}")
    public void refresh() {
        try {
            suggestions.refreshAll();
        } catch (Exception e) {
            log.error("Nightly suggestions failed: {}", e.getMessage(), e);
        }
    }
}
