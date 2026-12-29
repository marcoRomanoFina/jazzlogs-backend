package com.jazzlogs.backend.agent.tools;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.jazzlogs.backend.graph.ArtistCredits;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.LearnedTaste;
import com.jazzlogs.backend.graph.TagCount;
import com.jazzlogs.backend.graph.VocabularyDimension;
import com.jazzlogs.backend.track.TrackRepository;
import com.jazzlogs.backend.track.TrackRepository.TrackCardRow;
import com.jazzlogs.backend.track.TrackRepository.UserTrackActivityRow;

import lombok.AllArgsConstructor;

/**
 * What one user has done in JazzLogs, for {@link UserTasteTool}: what they
 * told the agent they like or dislike, the tracks they listened to, liked,
 * rated or saved, and what their favourites have in common in the graph. Its own class so the tool stays a
 * thin adapter and this can be tested against the real database. Notes are
 * left out on purpose: they are written about a track, not to be read back as
 * a taste profile.
 */
@Service
@AllArgsConstructor
public class UserTasteReader {

    /** The most recent tracks the user did something with; older ones are only counted. */
    static final int MAX_TRACKS = 20;

    /** A rating at or above this, out of 5, makes a track a favourite. */
    static final BigDecimal FAVOURITE_RATING = new BigDecimal("4.0");

    private static final int TOP_TAGS_PER_DIMENSION = 3;
    private static final int TOP_ARTISTS = 5;

    /** The most recent things they told the agent; older ones are left out. */
    static final int MAX_LEARNED = 50;

    private final TrackRepository trackRepository;
    private final GraphService graphService;

    public UserTaste read(UUID userId) {
        List<LearnedTaste> learned = graphService.findLearnedTaste(userId, MAX_LEARNED);
        List<UserTrackActivityRow> rows = trackRepository.findUserActivity(userId, MAX_TRACKS);
        if (rows.isEmpty()) {
            return new UserTaste(learned, 0, List.of(), null, Map.of(), List.of());
        }

        List<UUID> trackIds = rows.stream().map(UserTrackActivityRow::getTrackId).toList();
        Map<UUID, TrackCardRow> cards = trackRepository.findCards(trackIds).stream()
            .collect(Collectors.toMap(TrackCardRow::getId, Function.identity()));

        List<TrackActivity> tracks = rows.stream()
            .filter(row -> cards.containsKey(row.getTrackId()))
            .map(row -> toActivity(row, cards.get(row.getTrackId())))
            .toList();

        Basis basis = basisOf(rows);
        Map<VocabularyDimension, List<TagCount>> topTags = graphService.countTagsAmong(basis.trackIds()).entrySet().stream()
            .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().stream().limit(TOP_TAGS_PER_DIMENSION).toList()));
        List<ArtistCredits> topArtists = graphService.countArtistCreditsAmong(basis.trackIds()).stream()
            .limit(TOP_ARTISTS)
            .toList();

        return new UserTaste(learned, (int) rows.get(0).getTotalTracks(), tracks, basis.name(), topTags, topArtists);
    }

    /**
     * What their taste is read from: the tracks they rated highly or whose log
     * they liked; failing that, what they listened to; failing that, anything
     * they did.
     */
    private static Basis basisOf(List<UserTrackActivityRow> rows) {
        List<UUID> favourites = rows.stream().filter(UserTasteReader::isFavourite).map(UserTrackActivityRow::getTrackId).toList();
        if (!favourites.isEmpty()) {
            return new Basis("FAVOURITES", favourites);
        }
        List<UUID> listened = rows.stream().filter(UserTrackActivityRow::getListened).map(UserTrackActivityRow::getTrackId).toList();
        if (!listened.isEmpty()) {
            return new Basis("LISTENED", listened);
        }
        return new Basis("ACTIVITY", rows.stream().map(UserTrackActivityRow::getTrackId).toList());
    }

    private static boolean isFavourite(UserTrackActivityRow row) {
        return row.getLikedLog() || (row.getRating() != null && row.getRating().compareTo(FAVOURITE_RATING) >= 0);
    }

    private static TrackActivity toActivity(UserTrackActivityRow row, TrackCardRow card) {
        return new TrackActivity(
            row.getTrackId(),
            card.getName(),
            card.getArtistFullName(),
            card.getAlbumName(),
            row.getListened(),
            row.getLikedLog(),
            row.getRating() == null ? null : row.getRating().doubleValue(),
            row.getSavedForLater()
        );
    }

    private record Basis(String name, List<UUID> trackIds) {
    }

    /**
     * @param learned      what they told the agent they like or dislike, most recently said first
     * @param totalTracks  every track the user did something with, including those past {@link #MAX_TRACKS}
     * @param tracks       the most recent of them, most recent first
     * @param tasteBasedOn which tracks topTags and topArtists come from: FAVOURITES, LISTENED or ACTIVITY;
     *                     null when the user has done nothing yet
     * @param topTags      the most common tags among those tracks, per dimension
     * @param topArtists   the artists credited most often on them
     */
    public record UserTaste(
        List<LearnedTaste> learned,
        int totalTracks,
        List<TrackActivity> tracks,
        String tasteBasedOn,
        Map<VocabularyDimension, List<TagCount>> topTags,
        List<ArtistCredits> topArtists
    ) {
    }

    /**
     * One track and what the user did with it.
     *
     * @param rating out of 5, in half points; null if they didn't rate it
     */
    public record TrackActivity(
        UUID entityId,
        String entityName,
        String artist,
        String album,
        boolean listened,
        boolean likedLog,
        Double rating,
        boolean savedForLater
    ) {
    }

}
