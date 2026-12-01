package com.github.stormino.service.lists;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every day, the titles that joined followed lists go to the watchlist (for lists that ask for it). */
@Slf4j
@Component
@RequiredArgsConstructor
public class ListScheduler {

    private final ListService lists;

    @Scheduled(cron = "${hos.lists.cron:0 15 4 * * *}")
    public void check() {
        try {
            lists.checkAll();
        } catch (Exception e) {
            log.error("Daily list check failed: {}", e.getMessage(), e);
        }
    }
}
