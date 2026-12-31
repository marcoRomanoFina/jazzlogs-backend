package com.jazzlogs.backend.graph;

import java.time.LocalDate;

/**
 * Something the user told the agent they like or dislike — see {@link
 * GraphService#findLearnedTaste}.
 *
 * @param polarity   whether they like or dislike it
 * @param targetType what it is about
 * @param target     the track's or artist's id, or the tag's vocabulary code
 * @param name       the track's or artist's name, or the tag's label
 * @param saidOn     the day they last said it (UTC)
 */
public record LearnedTaste(TastePolarity polarity, TasteTargetType targetType, String target, String name, LocalDate saidOn) {
}
