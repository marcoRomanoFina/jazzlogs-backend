package com.jazzlogs.backend.graph;

/**
 * What a learned taste can be about: a catalog entity, found by its id, or a
 * vocabulary tag, found by its code. Each names the graph node label it lives
 * on, so a query is built from this enum and never from the model's input.
 */
public enum TasteTargetType {
    TRACK("Track", "id"),
    ARTIST("Artist", "id"),
    STYLE("Style", "code"),
    MOOD("Mood", "code"),
    CONTEXT("Context", "code"),
    RHYTHM("Rhythm", "code"),
    INSTRUMENT("Instrument", "code");

    private final String label;
    private final String key;

    TasteTargetType(String label, String key) {
        this.label = label;
        this.key = key;
    }

    /** The node label in the graph. */
    public String label() {
        return label;
    }

    /** The node property it is found by: {@code id} or {@code code}. */
    public String key() {
        return key;
    }

    /** Whether the target is a catalog entity (by id) rather than a vocabulary tag (by code). */
    public boolean isCatalogEntity() {
        return "id".equals(key);
    }
}
