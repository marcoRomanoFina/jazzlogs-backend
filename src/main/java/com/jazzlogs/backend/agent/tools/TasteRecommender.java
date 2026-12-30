package com.jazzlogs.backend.agent.tools;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToDoubleFunction;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.annotation.JsonIgnore;

import com.jazzlogs.backend.editorial.TrackEditorialRepository;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.LearnedTaste;
import com.jazzlogs.backend.graph.TagCount;
import com.jazzlogs.backend.graph.TastePolarity;
import com.jazzlogs.backend.graph.TasteConnections;
import com.jazzlogs.backend.graph.TasteTargetType;
import com.jazzlogs.backend.graph.VocabularyDimension;
import com.jazzlogs.backend.track.TrackRepository;
import com.jazzlogs.backend.track.TrackRepository.UserTrackActivityRow;

import lombok.AllArgsConstructor;

/**
 * Ranks the logged tracks a user has not heard by how they connect in the
 * graph to what the user loves, for {@link GraphRecommendTool}. Seeds are
 * their favourites (rated highly) and the tracks they told the agent they
 * love; failing those, what they listened to. Each pick comes with the paths
 * that earned it, so the agent can say why.
 *
 * <p>A shared tag is worth as much as it is rare in the catalog: two tracks
 * that are both hard bop, when nearly every log is, say little about taste;
 * two that share a mood only a couple of logs carry say a lot. And all the
 * shared tags together stay under one shared musician, so a pile of common
 * moods never outranks the same pianist.
 */
@Service
@AllArgsConstructor
public class TasteRecommender {

    /** How much of the user's activity is read: what they've heard is left out, what they loved seeds. */
    static final int MAX_ACTIVITY = 200;

    /** The agent reads one pick; a couple more leave it room to pass over one. */
    static final int MAX_RECOMMENDATIONS = 3;

    /** Positive reasons kept per pick; every negative one is kept, so the agent can be gentle about it. */
    static final int MAX_REASONS = 3;

    static final double LIKED_ARTIST = 4;
    static final double SHARED_MUSICIAN = 3;
    static final double LIKED_TAG = 2;
    static final double SHARED_STYLE_OR_MOOD = 1;
    static final double SHARED_OTHER_TAG = 0.5;
    static final double SAVED_FOR_LATER = 1;

    /** What all the shared tags of one pick can add up to — less than one shared musician. */
    static final double SHARED_TAGS_CAP = 2.5;

    private final TrackRepository trackRepository;
    private final TrackEditorialRepository trackEditorialRepository;
    private final GraphService graphService;

    /**
     * @param requiredCodes per dimension, codes a pick must carry at least one of; the
     *                      user's request, not their taste, so these tags never count as a reason
     */
    public Recommendations recommend(UUID userId, Map<VocabularyDimension, List<String>> requiredCodes) {
        List<LearnedTaste> learned = graphService.findLearnedTaste(userId, UserTasteReader.MAX_LEARNED);
        List<UserTrackActivityRow> activity = trackRepository.findUserActivity(userId, MAX_ACTIVITY);

        Map<UUID, String> seeds = seedsOf(activity, learned);
        boolean likesSomethingElse = learned.stream()
            .anyMatch(t -> t.polarity() == TastePolarity.LIKES && t.targetType() != TasteTargetType.TRACK);
        if (seeds.isEmpty() && !likesSomethingElse) {
            return new Recommendations(false, List.of(), List.of());
        }

        Set<UUID> excluded = new HashSet<>();
        activity.stream()
            .filter(row -> row.getListened() || row.getRating() != null)
            .forEach(row -> excluded.add(row.getTrackId()));
        learned.stream()
            .filter(t -> t.targetType() == TasteTargetType.TRACK)
            .forEach(t -> excluded.add(UUID.fromString(t.target())));
        List<UUID> catalog = trackEditorialRepository.findAllTrackIds();
        List<UUID> candidates = catalog.stream().filter(id -> !excluded.contains(id)).toList();
        if (candidates.isEmpty()) {
            return new Recommendations(true, List.of(), List.of());
        }

        Set<UUID> saved = new HashSet<>();
        activity.stream().filter(UserTrackActivityRow::getSavedForLater).forEach(row -> saved.add(row.getTrackId()));
        Set<String> requested = new HashSet<>();
        requiredCodes.forEach((dimension, codes) -> codes.forEach(code -> requested.add(dimension.name() + ":" + code)));
        ToDoubleFunction<String> rarity = rarityIn(catalog);

        List<Recommendation> picks = graphService.findTasteConnections(candidates, seeds.keySet(), requiredCodes).stream()
            .map(c -> score(c, learned, saved.contains(c.trackId()), requested, rarity))
            .sorted(Comparator.comparingDouble(Recommendation::score).reversed().thenComparing(Recommendation::entityName))
            .limit(MAX_RECOMMENDATIONS)
            .toList();
        return new Recommendations(true, seedsBehind(picks, seeds), picks);
    }

    /**
     * How rare each tag is among the logged tracks, from 1 (only one carries
     * it) down to 0 (all of them do): {@code ln(N / df) / ln(N)}, the
     * normalized inverse document frequency. Keyed {@code DIMENSION:code}.
     */
    private ToDoubleFunction<String> rarityIn(List<UUID> catalog) {
        int total = catalog.size();
        Map<String, Integer> carriedBy = new HashMap<>();
        graphService.countTagsAmong(catalog).forEach((dimension, counts) -> {
            for (TagCount count : counts) {
                carriedBy.put(dimension.name() + ":" + count.code(), count.tracks());
            }
        });
        return key -> rarity(carriedBy.getOrDefault(key, 1), total);
    }

    static double rarity(int carriedBy, int total) {
        if (total < 2) {
            return 1;
        }
        return Math.log((double) total / Math.max(1, carriedBy)) / Math.log(total);
    }

    /** What the user loves, each with why: tracks rated highly or they said they love, else what they listened to. */
    private static Map<UUID, String> seedsOf(List<UserTrackActivityRow> activity, List<LearnedTaste> learned) {
        Map<UUID, String> seeds = new LinkedHashMap<>();
        learned.stream()
            .filter(t -> t.polarity() == TastePolarity.LIKES && t.targetType() == TasteTargetType.TRACK)
            .forEach(t -> seeds.put(UUID.fromString(t.target()), "they said they love it"));
        activity.stream()
            .filter(UserTasteReader::isFavourite)
            .forEach(row -> seeds.putIfAbsent(row.getTrackId(),
                "they rated it " + row.getRating().stripTrailingZeros().toPlainString()));
        if (seeds.isEmpty()) {
            activity.stream().filter(UserTrackActivityRow::getListened)
                .forEach(row -> seeds.put(row.getTrackId(), "they listened to it"));
        }
        return seeds;
    }

    /** The seed tracks the picks' reasons go through, once each with why they are one. */
    private static List<Seed> seedsBehind(List<Recommendation> picks, Map<UUID, String> why) {
        Map<UUID, Seed> used = new LinkedHashMap<>();
        picks.stream()
            .flatMap(pick -> pick.reasons().stream())
            .filter(reason -> reason.viaTrackId() != null)
            .forEach(reason -> used.putIfAbsent(reason.viaTrackId(),
                new Seed(reason.via(), why.getOrDefault(reason.viaTrackId(), "a track they love"))));
        return List.copyOf(used.values());
    }

    /**
     * Weighs one candidate's paths; each artist or tag counts once, by its
     * strongest path. Shared tags are scaled by {@code rarity} and capped
     * together; what the user said they like or dislike is not, since they
     * said it.
     */
    static Recommendation score(
        TasteConnections c, List<LearnedTaste> learned, boolean savedForLater, Set<String> requested,
        ToDoubleFunction<String> rarity
    ) {
        Map<String, LearnedTaste> said = new LinkedHashMap<>();
        learned.forEach(t -> said.put(t.targetType() + ":" + t.target(), t));

        Map<String, Reason> reasons = new LinkedHashMap<>();
        for (TasteConnections.Artist artist : c.artists()) {
            LearnedTaste t = said.get(TasteTargetType.ARTIST + ":" + artist.id());
            if (t != null) {
                boolean likes = t.polarity() == TastePolarity.LIKES;
                reasons.put("ARTIST:" + artist.id(), new Reason(
                    (likes ? "LIKED_" : "DISLIKED_") + "ARTIST", artist.name(), "they told you", null,
                    likes ? LIKED_ARTIST : -LIKED_ARTIST));
            }
        }
        for (TasteConnections.Tag tag : c.tags()) {
            String key = tag.type() + ":" + tag.code();
            LearnedTaste t = said.get(key);
            if (t != null && !requested.contains(key)) {
                boolean likes = t.polarity() == TastePolarity.LIKES;
                reasons.put(key, new Reason(
                    (likes ? "LIKED_" : "DISLIKED_") + tag.type(), tag.name(), "they told you", null,
                    likes ? LIKED_TAG : -LIKED_TAG));
            }
        }
        for (TasteConnections.SharedMusician m : c.sharedMusicians()) {
            reasons.putIfAbsent("ARTIST:" + m.artistId(), new Reason(
                "SHARED_MUSICIAN", m.artistName(), m.viaTrackName(), m.viaTrackId(), SHARED_MUSICIAN));
        }
        for (TasteConnections.SharedTag tag : c.sharedTags()) {
            String key = tag.type() + ":" + tag.code();
            if (!requested.contains(key)) {
                double base = tag.type() == TasteTargetType.STYLE || tag.type() == TasteTargetType.MOOD
                    ? SHARED_STYLE_OR_MOOD : SHARED_OTHER_TAG;
                reasons.putIfAbsent(key, new Reason(
                    "SHARED_" + tag.type(), tag.name(), tag.viaTrackName(), tag.viaTrackId(), base * rarity.applyAsDouble(key)));
            }
        }
        if (savedForLater) {
            reasons.put("SAVED", new Reason("SAVED_FOR_LATER", c.trackName(), "they saved it to listen later", null, SAVED_FOR_LATER));
        }

        double sharedTags = reasons.values().stream().filter(Reason::isSharedTag).mapToDouble(Reason::weight).sum();
        double rest = reasons.values().stream().filter(r -> !r.isSharedTag()).mapToDouble(Reason::weight).sum();
        double score = Math.round((rest + Math.min(sharedTags, SHARED_TAGS_CAP)) * 10) / 10.0;

        List<Reason> kept = Stream.concat(
            reasons.values().stream().filter(r -> r.weight() < 0),
            reasons.values().stream().filter(r -> r.weight() > 0)
                .sorted(Comparator.comparingDouble(Reason::weight).reversed())
                .limit(MAX_REASONS)
        ).toList();
        return new Recommendation(c.trackId(), c.trackName(), score, new ArrayList<>(kept));
    }

    /**
     * @param hasTaste false when there is nothing to start from: no favourites, nothing
     *                 listened to, nothing they said they like
     * @param seeds    the tracks of theirs the reasons go through, each with why it is one
     * @param picks    best first; empty if nothing they haven't heard fits
     */
    public record Recommendations(boolean hasTaste, List<Seed> seeds, List<Recommendation> picks) {
    }

    /** A track of theirs a reason goes through, and why it counts as theirs ("they rated it 4.5"). */
    public record Seed(String name, String why) {
    }

    /**
     * @param score   how strongly it connects to their taste; 0 is no connection at all,
     *                below 0 it carries something they dislike
     * @param reasons the paths behind the score: everything they dislike on it, then the strongest of the rest
     */
    public record Recommendation(UUID entityId, String entityName, double score, List<Reason> reasons) {
    }

    /**
     * One path from the user's taste to the pick. Only kind, name and via
     * reach the model: the weight is already in the score.
     *
     * @param kind       e.g. SHARED_MUSICIAN, SHARED_MOOD, LIKED_ARTIST, DISLIKED_STYLE, SAVED_FOR_LATER
     * @param name       the musician, tag or track the path goes through
     * @param via        the seed track it comes through (see {@link Recommendations#seeds}),
     *                   or "they told you"
     * @param viaTrackId the seed track's id, or null when the path is not through one
     * @param weight     what it adds to the score
     */
    public record Reason(String kind, String name, String via, @JsonIgnore UUID viaTrackId, @JsonIgnore double weight) {

        @JsonIgnore
        boolean isSharedTag() {
            return kind.startsWith("SHARED_") && !kind.equals("SHARED_MUSICIAN");
        }
    }
}
