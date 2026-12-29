package com.jazzlogs.backend.agent.tools;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;

import com.jazzlogs.backend.editorial.TrackEditorialRepository;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.LearnedTaste;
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
 * their favourites (rated highly) and the tracks they told the
 * agent they love; failing those, what they listened to. Each pick comes with
 * the paths that earned it, so the agent can say why.
 */
@Service
@AllArgsConstructor
public class TasteRecommender {

    /** How much of the user's activity is read: what they've heard is left out, what they loved seeds. */
    static final int MAX_ACTIVITY = 200;

    static final int MAX_RECOMMENDATIONS = 5;

    /** Positive reasons kept per pick; every negative one is kept, so the agent can be gentle about it. */
    static final int MAX_REASONS = 4;

    static final double LIKED_ARTIST = 4;
    static final double SHARED_MUSICIAN = 3;
    static final double LIKED_TAG = 2;
    static final double SHARED_STYLE_OR_MOOD = 1;
    static final double SHARED_OTHER_TAG = 0.5;
    static final double SAVED_FOR_LATER = 1;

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
            return new Recommendations(false, List.of());
        }

        Set<UUID> excluded = new HashSet<>();
        activity.stream()
            .filter(row -> row.getListened() || row.getRating() != null)
            .forEach(row -> excluded.add(row.getTrackId()));
        learned.stream()
            .filter(t -> t.targetType() == TasteTargetType.TRACK)
            .forEach(t -> excluded.add(UUID.fromString(t.target())));
        List<UUID> candidates = trackEditorialRepository.findAllTrackIds().stream().filter(id -> !excluded.contains(id)).toList();
        if (candidates.isEmpty()) {
            return new Recommendations(true, List.of());
        }

        Set<UUID> saved = new HashSet<>();
        activity.stream().filter(UserTrackActivityRow::getSavedForLater).forEach(row -> saved.add(row.getTrackId()));
        Set<String> requested = new HashSet<>();
        requiredCodes.forEach((dimension, codes) -> codes.forEach(code -> requested.add(dimension.name() + ":" + code)));

        List<Recommendation> picks = graphService.findTasteConnections(candidates, seeds.keySet(), requiredCodes).stream()
            .map(c -> score(c, learned, seeds, saved.contains(c.trackId()), requested))
            .sorted(Comparator.comparingDouble(Recommendation::score).reversed().thenComparing(Recommendation::entityName))
            .limit(MAX_RECOMMENDATIONS)
            .toList();
        return new Recommendations(true, picks);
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

    /** Weighs one candidate's paths; each artist or tag counts once, by its strongest path. */
    static Recommendation score(
        TasteConnections c, List<LearnedTaste> learned, Map<UUID, String> seeds, boolean savedForLater, Set<String> requested
    ) {
        Map<String, LearnedTaste> said = new LinkedHashMap<>();
        learned.forEach(t -> said.put(t.targetType() + ":" + t.target(), t));

        Map<String, Reason> reasons = new LinkedHashMap<>();
        for (TasteConnections.Artist artist : c.artists()) {
            LearnedTaste t = said.get(TasteTargetType.ARTIST + ":" + artist.id());
            if (t != null) {
                boolean likes = t.polarity() == TastePolarity.LIKES;
                reasons.put("ARTIST:" + artist.id(), new Reason(
                    (likes ? "LIKED_" : "DISLIKED_") + "ARTIST", artist.name(), "they told you", likes ? LIKED_ARTIST : -LIKED_ARTIST));
            }
        }
        for (TasteConnections.Tag tag : c.tags()) {
            String key = tag.type() + ":" + tag.code();
            LearnedTaste t = said.get(key);
            if (t != null && !requested.contains(key)) {
                boolean likes = t.polarity() == TastePolarity.LIKES;
                reasons.put(key, new Reason(
                    (likes ? "LIKED_" : "DISLIKED_") + tag.type(), tag.name(), "they told you", likes ? LIKED_TAG : -LIKED_TAG));
            }
        }
        for (TasteConnections.SharedMusician m : c.sharedMusicians()) {
            reasons.putIfAbsent("ARTIST:" + m.artistId(), new Reason(
                "SHARED_MUSICIAN", m.artistName(), via(m.viaTrackId(), m.viaTrackName(), seeds), SHARED_MUSICIAN));
        }
        for (TasteConnections.SharedTag tag : c.sharedTags()) {
            String key = tag.type() + ":" + tag.code();
            if (!requested.contains(key)) {
                double weight = tag.type() == TasteTargetType.STYLE || tag.type() == TasteTargetType.MOOD
                    ? SHARED_STYLE_OR_MOOD : SHARED_OTHER_TAG;
                reasons.putIfAbsent(key, new Reason(
                    "SHARED_" + tag.type(), tag.name(), via(tag.viaTrackId(), tag.viaTrackName(), seeds), weight));
            }
        }
        if (savedForLater) {
            reasons.put("SAVED", new Reason("SAVED_FOR_LATER", c.trackName(), "they saved it to listen later", SAVED_FOR_LATER));
        }

        double score = reasons.values().stream().mapToDouble(Reason::weight).sum();
        List<Reason> kept = Stream.concat(
            reasons.values().stream().filter(r -> r.weight() < 0),
            reasons.values().stream().filter(r -> r.weight() > 0)
                .sorted(Comparator.comparingDouble(Reason::weight).reversed())
                .limit(MAX_REASONS)
        ).toList();
        return new Recommendation(c.trackId(), c.trackName(), score, new ArrayList<>(kept));
    }

    private static String via(UUID trackId, String trackName, Map<UUID, String> seeds) {
        return trackName + " — " + seeds.getOrDefault(trackId, "a track they love");
    }

    /**
     * @param hasTaste false when there is nothing to start from: no favourites, nothing
     *                 listened to, nothing they said they like
     * @param picks    best first; empty if nothing they haven't heard fits
     */
    public record Recommendations(boolean hasTaste, List<Recommendation> picks) {
    }

    /**
     * @param score   how strongly it connects to their taste; 0 is no connection at all,
     *                below 0 it carries something they dislike
     * @param reasons the paths behind the score: everything they dislike on it, then the strongest of the rest
     */
    public record Recommendation(UUID entityId, String entityName, double score, List<Reason> reasons) {
    }

    /**
     * One path from the user's taste to the pick.
     *
     * @param kind   e.g. SHARED_MUSICIAN, SHARED_MOOD, LIKED_ARTIST, DISLIKED_STYLE, SAVED_FOR_LATER
     * @param name   the musician, tag or track the path goes through
     * @param via    where it comes from: the seed track and why it is one, or "they told you"
     * @param weight what it adds to the score
     */
    public record Reason(String kind, String name, String via, double weight) {
    }
}
