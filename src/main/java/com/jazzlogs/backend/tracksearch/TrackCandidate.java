package com.jazzlogs.backend.tracksearch;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.jazzlogs.backend.editorial.BlockContentCategory;
import com.jazzlogs.backend.graph.VocabularyDimension;

/**
 * One track a search came back with — enough to decide between candidates
 * without opening any log: what it is and why it matched.
 *
 * @param entityId        the track's catalog id
 * @param entityName      the track's name
 * @param artistFullName  the album's credited artists, joined in credited order
 * @param album           the album it is on
 * @param profile         how it sounds: its levels, tempo feel, vocals and kind of composition
 * @param matchedTags     the requested vocabulary codes it carries, per dimension;
 *                        empty if the search asked for none
 * @param closestPassage  the part of its log closest to the search phrase;
 *                        {@code null} if the search had no phrase
 * @param alreadyListened whether the user this search is for has listened to it
 * @param artistRole      when the search was scoped to an artist, how they are credited
 *                        on this track (LEADER, SIDEMAN); {@code null} otherwise
 * @param yourRating      the rating, out of 5, the user this search is for gave it;
 *                        {@code null} if they haven't rated it
 */
public record TrackCandidate(
    UUID entityId,
    String entityName,
    String artistFullName,
    String album,
    Profile profile,
    Map<VocabularyDimension, List<String>> matchedTags,
    Passage closestPassage,
    boolean alreadyListened,
    String artistRole,
    Double yourRating
) {

    /**
     * The track's own fixed attributes, each one of its enum's names, or null when not set.
     *
     * @param vocalProfile    INSTRUMENTAL or VOCAL
     * @param energy          LOW, MEDIUM or HIGH
     * @param accessibility   LOW, MEDIUM or HIGH — how easy it is to get into
     * @param moodIntensity   LOW, MEDIUM or HIGH
     * @param tempoFeel       BALLAD, SLOW, MEDIUM, UP_TEMPO or BURNING
     * @param compositionType ORIGINAL, STANDARD, COVER, CONTRAFACT or TRADITIONAL
     */
    public record Profile(
        String vocalProfile,
        String energy,
        String accessibility,
        String moodIntensity,
        String tempoFeel,
        String compositionType
    ) {
    }

    /**
     * A block of a log and how close it is to the search phrase.
     *
     * @param similarity cosine similarity rounded to two decimals, higher is closer
     */
    public record Passage(BlockContentCategory category, String text, double similarity) {
    }
}
