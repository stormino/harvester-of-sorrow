package com.github.stormino.service;

/** A title was saved without knowing whether a source has it: look it up now. */
public record WatchlistSavedEvent(String itemId) {}
