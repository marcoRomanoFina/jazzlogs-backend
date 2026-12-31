package com.jazzlogs.backend.graph;

/**
 * Which way a user's learned taste points — the type of the edge from their
 * {@code User} node. The two are exclusive: recording one removes the other.
 */
public enum TastePolarity {
    LIKES,
    DISLIKES;

    public TastePolarity opposite() {
        return this == LIKES ? DISLIKES : LIKES;
    }
}
