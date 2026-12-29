package com.jazzlogs.backend.graph;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Service;


import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Reads and writes to Neo4j on behalf of other domains (User, Album/Track/Artist).
 *
 * Two failure policies, by design:
 *  - Node sync methods (syncAlbumNode/syncTrackNode) mirror Postgres truth into
 *    Neo4j as a side effect; if Neo4j is down they log and swallow, since the
 *    Postgres write they're attached to must not be blocked by a graph outage.
 *  - Everything else (relationships, tag/personnel reads) IS the point of the
 *    request — there's no Postgres fallback to protect — so failures propagate
 *    as GraphWriteException, which the global handler turns into a 502.
 */
@Slf4j
@Service
@AllArgsConstructor
public class GraphService {

    private final Neo4jClient neo4jClient;

    public void syncAlbumNode(UUID albumId, String name) {
        try {
            neo4jClient.query("MERGE (a:Album {id: $id}) SET a.name = $name")
                .bind(albumId.toString()).to("id")
                .bind(name).to("name")
                .run();
        } catch (Exception ex) {
            log.error("Failed to sync Neo4j :Album node for id={}", albumId, ex);
        }
    }

    public void syncTrackNode(UUID trackId, String name) {
        try {
            neo4jClient.query("MERGE (t:Track {id: $id}) SET t.name = $name")
                .bind(trackId.toString()).to("id")
                .bind(name).to("name")
                .run();
        } catch (Exception ex) {
            log.error("Failed to sync Neo4j :Track node for id={}", trackId, ex);
        }
    }

    public void syncArtistNode(UUID artistId, String name) {
        try {
            neo4jClient.query("MERGE (a:Artist {id: $id}) SET a.name = $name")
                .bind(artistId.toString()).to("id")
                .bind(name).to("name")
                .run();
        } catch (Exception ex) {
            log.error("Failed to sync Neo4j :Artist node for id={}", artistId, ex);
        }
    }

    public void syncPlaylistNode(UUID playlistId, String name) {
        try {
            neo4jClient.query("MERGE (p:Playlist {id: $id}) SET p.name = $name")
                .bind(playlistId.toString()).to("id")
                .bind(name).to("name")
                .run();
        } catch (Exception ex) {
            log.error("Failed to sync Neo4j :Playlist node for id={}", playlistId, ex);
        }
    }

    /** Brings a Series into the graph, tags-only — no other relationships (BELONGS_TO/track edges) apply to series. */
    public void syncSeriesNode(UUID seriesId, String name) {
        try {
            neo4jClient.query("MERGE (s:Series {id: $id}) SET s.name = $name")
                .bind(seriesId.toString()).to("id")
                .bind(name).to("name")
                .run();
        } catch (Exception ex) {
            log.error("Failed to sync Neo4j :Series node for id={}", seriesId, ex);
        }
    }

    public void addTrackToAlbum(UUID albumId, UUID trackId, int trackNumber) {
        write("add CONTAINS album=" + albumId + " track=" + trackId, () ->
            neo4jClient.query("""
                    MATCH (al:Album {id: $albumId}), (tr:Track {id: $trackId})
                    MERGE (al)-[c:CONTAINS]->(tr)
                    SET c.trackNumber = $trackNumber
                    """)
                .bind(albumId.toString()).to("albumId")
                .bind(trackId.toString()).to("trackId")
                .bind(trackNumber).to("trackNumber")
                .run());
    }

    /**
     * Every album where this artist appears as a sideman ({@code SIDEMAN_ON}),
     * not as the leading artist — unpaged: a small, cheap-to-read set even
     * for a prolific session musician. The caller (ArtistService.getSidemanAlbums)
     * paginates over these ids in Postgres instead of paging this query.
     *
     * @param artistId the artist
     * @return every album id this artist plays sideman on, unordered
     */
    public List<UUID> getSidemanAlbumIds(UUID artistId) {
        return read("read SIDEMAN_ON album ids for artist=" + artistId, () ->
            neo4jClient.query("""
                    MATCH (ar:Artist {id: $artistId})-[:SIDEMAN_ON]->(al:Album)
                    RETURN al.id AS albumId
                    """)
                .bind(artistId.toString()).to("artistId")
                .fetch()
                .all()
                .stream()
                .map(row -> UUID.fromString((String) row.get("albumId")))
                .toList());
    }

    /**
     * MATCH-then-MERGE, not create-if-missing: if the :User or :Album node isn't
     * there (e.g. it was created while Neo4j was down), this silently touches
     * nothing — same as every other relationship write here. Callers that want
     * this to be non-blocking (see ListenService) catch the GraphWriteException
     * this throws on failure; it's not swallowed in here.
     */
    public void markAlbumListened(UUID userId, UUID albumId, Instant listenedAt) {
        write("add LISTENED user=" + userId + " album=" + albumId, () ->
            neo4jClient.query("""
                    MATCH (u:User {id: $userId})
                    MATCH (al:Album {id: $albumId})
                    MERGE (u)-[l:LISTENED]->(al)
                    SET l.listenedAt = $listenedAt
                    """)
                .bind(userId.toString()).to("userId")
                .bind(albumId.toString()).to("albumId")
                // Instant itself isn't a type the driver's automatic Java ->
                // Cypher conversion understands (see Values.value(Object)) —
                // it needs an offset/zone attached, and Instant is by
                // definition UTC already, so UTC is not a lossy choice here.
                .bind(listenedAt.atOffset(ZoneOffset.UTC)).to("listenedAt")
                .run());
    }

    /**
     * Delete-then-recreate, same contract as markAlbumListened — a rating can change,
     * so any stale RATED_TRACK edge must go before the new one lands.
     * TrackRatingService catches the GraphWriteException this throws on failure.
     */
    public void rateTrack(UUID userId, UUID trackId, BigDecimal rating, Instant ratedAt) {
        write("set RATED_TRACK user=" + userId + " track=" + trackId, () ->
            neo4jClient.query("""
                    MATCH (u:User {id: $userId})
                    MATCH (tr:Track {id: $trackId})
                    OPTIONAL MATCH (u)-[old:RATED_TRACK]->(tr)
                    DELETE old
                    MERGE (u)-[r:RATED_TRACK]->(tr)
                    SET r.rating = $rating, r.ratedAt = $ratedAt
                    """)
                .bind(userId.toString()).to("userId")
                .bind(trackId.toString()).to("trackId")
                // See rateAlbum's comment — same BigDecimal/Instant conversion.
                .bind(rating.doubleValue()).to("rating")
                .bind(ratedAt.atOffset(ZoneOffset.UTC)).to("ratedAt")
                .run());
    }

    // --- Track relationships ---

    public void addPerformance(UUID artistId, UUID trackId, String role, List<String> instrumentCodes, boolean primaryCredit) {
        Map<String, Object> params = new HashMap<>();
        params.put("artistId", artistId.toString());
        params.put("trackId", trackId.toString());
        params.put("role", role);
        params.put("instruments", instrumentCodes);
        params.put("primaryCredit", primaryCredit);

        write("add PERFORMED_ON artist=" + artistId + " track=" + trackId, () ->
            neo4jClient.query("""
                    MATCH (ar:Artist {id: $artistId}), (tr:Track {id: $trackId})
                    MERGE (ar)-[p:PERFORMED_ON]->(tr)
                    SET p.role = $role, p.instruments = $instruments, p.primaryCredit = $primaryCredit
                    """)
                .bindAll(params)
                .run());
    }

    public void replaceTrackStyles(UUID trackId, List<String> styleCodes) {
        replaceTags("Track", trackId, "BELONGS_TO", "Style", styleCodes);
    }

    public void replaceTrackMoods(UUID trackId, List<String> moodCodes) {
        replaceTags("Track", trackId, "EVOKES_MOOD", "Mood", moodCodes);
    }

    public void replaceTrackContexts(UUID trackId, List<String> contextCodes) {
        replaceTags("Track", trackId, "PERFECT_FOR", "Context", contextCodes);
    }

    public void replaceRhythms(UUID trackId, List<String> rhythmCodes) {
        replaceTags("Track", trackId, "HAS_RHYTHM", "Rhythm", rhythmCodes);
    }

    public void replaceFeaturedInstruments(UUID trackId, List<String> instrumentCodes) {
        replaceTags("Track", trackId, "FEATURES_INSTRUMENT", "Instrument", instrumentCodes);
    }

    /** Same MATCH-then-MERGE / non-swallowed-here contract as markAlbumListened. */
    public void markTrackListened(UUID userId, UUID trackId, Instant listenedAt) {
        write("add LISTENED user=" + userId + " track=" + trackId, () ->
            neo4jClient.query("""
                    MATCH (u:User {id: $userId})
                    MATCH (tr:Track {id: $trackId})
                    MERGE (u)-[l:LISTENED]->(tr)
                    SET l.listenedAt = $listenedAt
                    """)
                .bind(userId.toString()).to("userId")
                .bind(trackId.toString()).to("trackId")
                // See markAlbumListened's comment — same Instant conversion.
                .bind(listenedAt.atOffset(ZoneOffset.UTC)).to("listenedAt")
                .run());
    }

    public List<VocabularyTag> getTrackStyles(UUID trackId) {
        return getTags("Track", trackId, "BELONGS_TO", "Style");
    }

    public List<VocabularyTag> getTrackMoods(UUID trackId) {
        return getTags("Track", trackId, "EVOKES_MOOD", "Mood");
    }

    public List<VocabularyTag> getTrackContexts(UUID trackId) {
        return getTags("Track", trackId, "PERFECT_FOR", "Context");
    }

    public List<VocabularyTag> getTrackRhythms(UUID trackId) {
        return getTags("Track", trackId, "HAS_RHYTHM", "Rhythm");
    }

    public List<VocabularyTag> getTrackFeaturedInstruments(UUID trackId) {
        return getTags("Track", trackId, "FEATURES_INSTRUMENT", "Instrument");
    }

    @SuppressWarnings("unchecked")
    public List<TrackPerformerEntry> getTrackPerformers(UUID trackId) {
        return read("read performers for track=" + trackId, () ->
            neo4jClient.query("""
                    MATCH (ar:Artist)-[p:PERFORMED_ON]->(tr:Track {id: $trackId})
                    RETURN ar.id AS artistId, ar.name AS artistName, p.role AS role,
                           p.instruments AS instruments, p.primaryCredit AS primaryCredit
                    """)
                .bind(trackId.toString()).to("trackId")
                .fetch()
                .all()
                .stream()
                .map(row -> new TrackPerformerEntry(
                    UUID.fromString((String) row.get("artistId")),
                    (String) row.get("artistName"),
                    (String) row.get("role"),
                    row.get("instruments") == null ? List.of() : (List<String>) row.get("instruments"),
                    Boolean.TRUE.equals(row.get("primaryCredit"))
                ))
                .toList());
    }

    /**
     * Every track's placement within its album, keyed by trackId — used to
     * assign the next upload-order position (see {@code TrackService#createOrUpdateTrack}).
     */
    public List<TrackPlacement> getTrackPlacements(UUID albumId) {
        return read("read track placements for album=" + albumId, () ->
            neo4jClient.query("""
                    MATCH (:Album {id: $albumId})-[c:CONTAINS]->(tr:Track)
                    RETURN tr.id AS trackId, c.trackNumber AS trackNumber
                    """)
                .bind(albumId.toString()).to("albumId")
                .fetch()
                .all()
                .stream()
                .map(row -> new TrackPlacement(
                    UUID.fromString((String) row.get("trackId")),
                    row.get("trackNumber") == null ? null : ((Number) row.get("trackNumber")).intValue()
                ))
                .toList());
    }

    /** Single-track placement lookup — for building a TrackDto right after creation. */
    public TrackPlacement getTrackPlacement(UUID trackId) {
        return read("read placement for track=" + trackId, () ->
            neo4jClient.query("""
                    MATCH (:Album)-[c:CONTAINS]->(tr:Track {id: $trackId})
                    RETURN c.trackNumber AS trackNumber
                    """)
                .bind(trackId.toString()).to("trackId")
                .fetch()
                .one()
                .map(row -> new TrackPlacement(
                    trackId,
                    row.get("trackNumber") == null ? null : ((Number) row.get("trackNumber")).intValue()
                ))
                .orElse(new TrackPlacement(trackId, null)));
    }

    // --- Artist relationships ---

    public void setPrimaryInstrument(UUID artistId, String instrumentCode) {
        write("add PLAYS_INSTRUMENT artist=" + artistId + " instrument=" + instrumentCode, () ->
            neo4jClient.query("""
                    MATCH (ar:Artist {id: $artistId}), (i:Instrument {code: $instrumentCode})
                    MERGE (ar)-[:PLAYS_INSTRUMENT]->(i)
                    """)
                .bind(artistId.toString()).to("artistId")
                .bind(instrumentCode).to("instrumentCode")
                .run());
    }

    public void replaceArtistStyles(UUID artistId, List<String> styleCodes) {
        replaceTags("Artist", artistId, "HAS_STYLE", "Style", styleCodes);
    }

    public void replaceArtistContexts(UUID artistId, List<String> contextCodes) {
        replaceTags("Artist", artistId, "PERFECT_FOR", "Context", contextCodes);
    }

    /**
     * Creates/updates the {@code SIMILAR_TO} edge from one artist to
     * another, with a curated {@code reason} — see {@link
     * #getSimilarArtists}, which reads it back. Unidirectional by default
     * ({@code artistId -> similarArtistId} only); {@code bidirectional=true}
     * also creates the reverse edge with the same {@code reason}.
     *
     * @param artistId        the artist
     * @param similarArtistId the similar artist
     * @param reason          the curated reason, shown as-is on both edges if bidirectional
     * @param bidirectional   whether to also create the reverse edge
     */
    public void addSimilarArtist(UUID artistId, UUID similarArtistId, String reason, boolean bidirectional) {
        write("add SIMILAR_TO artist=" + artistId + " similar=" + similarArtistId, () -> {
            neo4jClient.query("""
                    MATCH (a1:Artist {id: $artistId}), (a2:Artist {id: $similarArtistId})
                    MERGE (a1)-[r:SIMILAR_TO]->(a2)
                    SET r.reason = $reason
                    """)
                .bind(artistId.toString()).to("artistId")
                .bind(similarArtistId.toString()).to("similarArtistId")
                .bind(reason).to("reason")
                .run();

            if (bidirectional) {
                neo4jClient.query("""
                        MATCH (a1:Artist {id: $artistId}), (a2:Artist {id: $similarArtistId})
                        MERGE (a2)-[r:SIMILAR_TO]->(a1)
                        SET r.reason = $reason
                        """)
                    .bind(artistId.toString()).to("artistId")
                    .bind(similarArtistId.toString()).to("similarArtistId")
                    .bind(reason).to("reason")
                    .run();
            }
        });
    }

    /**
     * Removes the {@code SIMILAR_TO} edge from one artist to another, if it
     * exists — a no-op otherwise. {@code bidirectional=true} also removes
     * the reverse edge, mirroring {@link #addSimilarArtist}; it doesn't
     * check whether the reverse edge was actually created bidirectionally
     * in the first place, just removes it if present.
     *
     * @param artistId        the artist
     * @param similarArtistId the similar artist
     * @param bidirectional   whether to also remove the reverse edge
     */
    public void removeSimilarArtist(UUID artistId, UUID similarArtistId, boolean bidirectional) {
        write("remove SIMILAR_TO artist=" + artistId + " similar=" + similarArtistId, () -> {
            neo4jClient.query("""
                    MATCH (a1:Artist {id: $artistId})-[r:SIMILAR_TO]->(a2:Artist {id: $similarArtistId})
                    DELETE r
                    """)
                .bind(artistId.toString()).to("artistId")
                .bind(similarArtistId.toString()).to("similarArtistId")
                .run();

            if (bidirectional) {
                neo4jClient.query("""
                        MATCH (a2:Artist {id: $similarArtistId})-[r:SIMILAR_TO]->(a1:Artist {id: $artistId})
                        DELETE r
                        """)
                    .bind(artistId.toString()).to("artistId")
                    .bind(similarArtistId.toString()).to("similarArtistId")
                    .run();
            }
        });
    }

    public List<VocabularyTag> getArtistInstruments(UUID artistId) {
        return getTags("Artist", artistId, "PLAYS_INSTRUMENT", "Instrument");
    }

    public List<VocabularyTag> getArtistStyles(UUID artistId) {
        return getTags("Artist", artistId, "HAS_STYLE", "Style");
    }

    public List<VocabularyTag> getArtistContexts(UUID artistId) {
        return getTags("Artist", artistId, "PERFECT_FOR", "Context");
    }

    public List<SimilarArtistEntry> getSimilarArtists(UUID artistId) {
        return read("read SIMILAR_TO for artist=" + artistId, () ->
            neo4jClient.query("""
                    MATCH (ar:Artist {id: $artistId})-[r:SIMILAR_TO]->(other:Artist)
                    RETURN other.id AS artistId, other.name AS name, r.reason AS reason
                    """)
                .bind(artistId.toString()).to("artistId")
                .fetch()
                .all()
                .stream()
                .map(row -> new SimilarArtistEntry(
                    UUID.fromString((String) row.get("artistId")),
                    (String) row.get("name"),
                    (String) row.get("reason")
                ))
                .toList());
    }

    @SuppressWarnings("unchecked")
    public List<ArtistAlbumAppearance> getArtistAlbumAppearances(UUID artistId) {
        return read("read album appearances for artist=" + artistId, () ->
            neo4jClient.query("""
                    MATCH (ar:Artist {id: $artistId})-[r:LEADER_OF|SIDEMAN_ON]->(al:Album)
                    RETURN al.id AS albumId, al.name AS albumName, type(r) AS relType, r.instruments AS instruments
                    """)
                .bind(artistId.toString()).to("artistId")
                .fetch()
                .all()
                .stream()
                .map(row -> new ArtistAlbumAppearance(
                    UUID.fromString((String) row.get("albumId")),
                    (String) row.get("albumName"),
                    "LEADER_OF".equals(row.get("relType")) ? "LEADER" : "SIDEMAN",
                    row.get("instruments") == null ? List.of() : (List<String>) row.get("instruments")
                ))
                .toList());
    }

    @SuppressWarnings("unchecked")
    public List<ArtistTrackAppearance> getArtistTrackAppearances(UUID artistId) {
        return read("read track appearances for artist=" + artistId, () ->
            neo4jClient.query("""
                    MATCH (ar:Artist {id: $artistId})-[p:PERFORMED_ON]->(tr:Track)
                    RETURN tr.id AS trackId, tr.name AS trackName, p.role AS role,
                           p.instruments AS instruments, p.primaryCredit AS primaryCredit
                    """)
                .bind(artistId.toString()).to("artistId")
                .fetch()
                .all()
                .stream()
                .map(row -> new ArtistTrackAppearance(
                    UUID.fromString((String) row.get("trackId")),
                    (String) row.get("trackName"),
                    (String) row.get("role"),
                    row.get("instruments") == null ? List.of() : (List<String>) row.get("instruments"),
                    Boolean.TRUE.equals(row.get("primaryCredit"))
                ))
                .toList());
    }

    // --- Playlist relationships ---

    /** Same MATCH-then-MERGE / non-swallowed-here contract as markAlbumListened/markTrackListened. */
    public void markPlaylistListened(UUID userId, UUID playlistId, Instant listenedAt) {
        write("add LISTENED user=" + userId + " playlist=" + playlistId, () ->
            neo4jClient.query("""
                    MATCH (u:User {id: $userId})
                    MATCH (p:Playlist {id: $playlistId})
                    MERGE (u)-[l:LISTENED]->(p)
                    SET l.listenedAt = $listenedAt
                    """)
                .bind(userId.toString()).to("userId")
                .bind(playlistId.toString()).to("playlistId")
                // See markAlbumListened's comment — same Instant conversion.
                .bind(listenedAt.atOffset(ZoneOffset.UTC)).to("listenedAt")
                .run());
    }

    /** MATCH-then-MERGE, single edge — PlaylistService.addTrack's sync target. */
    public void addPlaylistTrack(UUID playlistId, UUID trackId, int position) {
        write("add BELONGS_TO track=" + trackId + " playlist=" + playlistId, () ->
            neo4jClient.query("""
                    MATCH (tr:Track {id: $trackId}), (p:Playlist {id: $playlistId})
                    MERGE (tr)-[b:BELONGS_TO]->(p)
                    SET b.position = $position
                    """)
                .bind(trackId.toString()).to("trackId")
                .bind(playlistId.toString()).to("playlistId")
                .bind(position).to("position")
                .run());
    }

    /**
     * Full node delete — {@code DETACH DELETE} removes every relationship
     * touching this node too (BELONGS_TO, style/mood/context tag edges,
     * LISTENED, ...), regardless of direction, so no separate cleanup per
     * edge type is needed. PlaylistService.delete's sync target. A no-op if
     * the node is already gone (e.g. a retried sync after the first attempt
     * actually succeeded).
     */
    public void deletePlaylistNode(UUID playlistId) {
        write("delete Playlist node id=" + playlistId, () ->
            neo4jClient.query("MATCH (p:Playlist {id: $id}) DETACH DELETE p")
                .bind(playlistId.toString()).to("id")
                .run());
    }

    /** Single edge delete — PlaylistService.removeTrack's sync target. */
    public void removePlaylistTrack(UUID playlistId, UUID trackId) {
        write("remove BELONGS_TO track=" + trackId + " playlist=" + playlistId, () ->
            neo4jClient.query("""
                    MATCH (:Track {id: $trackId})-[r:BELONGS_TO]->(:Playlist {id: $playlistId})
                    DELETE r
                    """)
                .bind(trackId.toString()).to("trackId")
                .bind(playlistId.toString()).to("playlistId")
                .run());
    }

    /**
     * MATCH on the existing edges only — no MERGE, no DELETE. The set of
     * BELONGS_TO edges doesn't change on a reorder, only their position, so
     * unlike addPlaylistTrack/removePlaylistTrack this can't create or remove
     * relationships, only update the ones already there.
     */
    public void reorderPlaylistTracks(UUID playlistId, Map<UUID, Integer> positions) {
        write("reorder BELONGS_TO tracks for playlist=" + playlistId, () -> {
            if (positions.isEmpty()) {
                return;
            }
            List<Map<String, Object>> rows = positions.entrySet().stream()
                .map(entry -> Map.<String, Object>of("trackId", entry.getKey().toString(), "position", entry.getValue()))
                .toList();
            neo4jClient.query("""
                    MATCH (p:Playlist {id: $playlistId})
                    UNWIND $rows AS row
                    MATCH (tr:Track {id: row.trackId})-[b:BELONGS_TO]->(p)
                    SET b.position = row.position
                    """)
                .bind(playlistId.toString()).to("playlistId")
                .bind(rows).to("rows")
                .run();
        });
    }

    /**
     * Clear + recreate all three vocab relationship types together (style/mood/
     * context) — always recreated as one unit from PlaylistService. Neo4j-only,
     * same failure policy as Album's addStyle/addMood/addContext: synchronous,
     * propagates GraphWriteException on failure (no Postgres table backing this,
     * nothing to fall back to). Targets nodes already seeded by VocabularySeeder;
     * never creates vocabulary nodes here.
     */
    public void setPlaylistTags(
        UUID playlistId, List<String> styleCodes, List<String> moodCodes, List<String> contextCodes, List<String> instrumentCodes
    ) {
        write("set tags for playlist=" + playlistId, () -> {
            replaceVocabEdges("Playlist", playlistId, "Style", "BELONGS_TO", styleCodes);
            replaceVocabEdges("Playlist", playlistId, "Mood", "EVOKES_MOOD", moodCodes);
            replaceVocabEdges("Playlist", playlistId, "Context", "PERFECT_FOR", contextCodes);
            replaceVocabEdges("Playlist", playlistId, "Instrument", "FEATURES_INSTRUMENT", instrumentCodes);
        });
    }

    /** Same as {@link #setPlaylistTags} — a Series' style/mood/context/featured instruments, always recreated as one unit from SeriesService. */
    public void setSeriesTags(
        UUID seriesId, List<String> styleCodes, List<String> moodCodes, List<String> contextCodes, List<String> instrumentCodes
    ) {
        write("set tags for series=" + seriesId, () -> {
            replaceVocabEdges("Series", seriesId, "Style", "BELONGS_TO", styleCodes);
            replaceVocabEdges("Series", seriesId, "Mood", "EVOKES_MOOD", moodCodes);
            replaceVocabEdges("Series", seriesId, "Context", "PERFECT_FOR", contextCodes);
            replaceVocabEdges("Series", seriesId, "Instrument", "FEATURES_INSTRUMENT", instrumentCodes);
        });
    }

    public List<VocabularyTag> getPlaylistStyles(UUID playlistId) {
        return getTags("Playlist", playlistId, "BELONGS_TO", "Style");
    }

    public List<VocabularyTag> getPlaylistMoods(UUID playlistId) {
        return getTags("Playlist", playlistId, "EVOKES_MOOD", "Mood");
    }

    public List<VocabularyTag> getPlaylistContexts(UUID playlistId) {
        return getTags("Playlist", playlistId, "PERFECT_FOR", "Context");
    }

    public List<VocabularyTag> getPlaylistFeaturedInstruments(UUID playlistId) {
        return getTags("Playlist", playlistId, "FEATURES_INSTRUMENT", "Instrument");
    }

    public List<VocabularyTag> getSeriesStyles(UUID seriesId) {
        return getTags("Series", seriesId, "BELONGS_TO", "Style");
    }

    public List<VocabularyTag> getSeriesMoods(UUID seriesId) {
        return getTags("Series", seriesId, "EVOKES_MOOD", "Mood");
    }

    public List<VocabularyTag> getSeriesContexts(UUID seriesId) {
        return getTags("Series", seriesId, "PERFECT_FOR", "Context");
    }

    public List<VocabularyTag> getSeriesFeaturedInstruments(UUID seriesId) {
        return getTags("Series", seriesId, "FEATURES_INSTRUMENT", "Instrument");
    }

    /**
     * Batch versions of getPlaylistStyles/Moods/Contexts/FeaturedInstruments —
     * one query for a whole catalogue page instead of one per playlist (see
     * PlaylistService.toCatalogueDto). Same shape as getTagsForAlbum,
     * grouped by playlistId instead of trackId; a playlist with none of this
     * tag type simply has no entry, callers treat that as an empty list.
     */
    public Map<UUID, List<VocabularyTag>> getPlaylistStylesBatch(List<UUID> playlistIds) {
        return getTagsForPlaylists(playlistIds, "BELONGS_TO", "Style");
    }

    public Map<UUID, List<VocabularyTag>> getPlaylistMoodsBatch(List<UUID> playlistIds) {
        return getTagsForPlaylists(playlistIds, "EVOKES_MOOD", "Mood");
    }

    public Map<UUID, List<VocabularyTag>> getPlaylistContextsBatch(List<UUID> playlistIds) {
        return getTagsForPlaylists(playlistIds, "PERFECT_FOR", "Context");
    }

    public Map<UUID, List<VocabularyTag>> getPlaylistFeaturedInstrumentsBatch(List<UUID> playlistIds) {
        return getTagsForPlaylists(playlistIds, "FEATURES_INSTRUMENT", "Instrument");
    }

    /** Batch versions of getSeriesStyles/Moods/Contexts/FeaturedInstruments — one query for a whole catalogue page instead of one per series. */
    public Map<UUID, List<VocabularyTag>> getSeriesStylesBatch(List<UUID> seriesIds) {
        return getTagsForSeries(seriesIds, "BELONGS_TO", "Style");
    }

    public Map<UUID, List<VocabularyTag>> getSeriesMoodsBatch(List<UUID> seriesIds) {
        return getTagsForSeries(seriesIds, "EVOKES_MOOD", "Mood");
    }

    public Map<UUID, List<VocabularyTag>> getSeriesContextsBatch(List<UUID> seriesIds) {
        return getTagsForSeries(seriesIds, "PERFECT_FOR", "Context");
    }

    public Map<UUID, List<VocabularyTag>> getSeriesFeaturedInstrumentsBatch(List<UUID> seriesIds) {
        return getTagsForSeries(seriesIds, "FEATURES_INSTRUMENT", "Instrument");
    }

    private Map<UUID, List<VocabularyTag>> getTagsForPlaylists(List<UUID> playlistIds, String relationshipType, String targetLabel) {
        if (playlistIds.isEmpty()) {
            return Map.of();
        }
        List<String> ids = playlistIds.stream().map(UUID::toString).toList();
        return read("read " + relationshipType + " for playlists=" + playlistIds.size(), () ->
            neo4jClient.query(
                    "MATCH (p:Playlist)-[:" + relationshipType + "]->(n:" + targetLabel + ") "
                        + "WHERE p.id IN $playlistIds "
                        + "RETURN p.id AS playlistId, n.code AS code, n.label AS label")
                .bind(ids).to("playlistIds")
                .fetch()
                .all()
                .stream()
                .collect(Collectors.groupingBy(
                    row -> UUID.fromString((String) row.get("playlistId")),
                    Collectors.mapping(
                        row -> new VocabularyTag((String) row.get("code"), (String) row.get("label")),
                        Collectors.toList()
                    )
                )));
    }

    private Map<UUID, List<VocabularyTag>> getTagsForSeries(List<UUID> seriesIds, String relationshipType, String targetLabel) {
        if (seriesIds.isEmpty()) {
            return Map.of();
        }
        List<String> ids = seriesIds.stream().map(UUID::toString).toList();
        return read("read " + relationshipType + " for series=" + seriesIds.size(), () ->
            neo4jClient.query(
                    "MATCH (s:Series)-[:" + relationshipType + "]->(n:" + targetLabel + ") "
                        + "WHERE s.id IN $seriesIds "
                        + "RETURN s.id AS seriesId, n.code AS code, n.label AS label")
                .bind(ids).to("seriesIds")
                .fetch()
                .all()
                .stream()
                .collect(Collectors.groupingBy(
                    row -> UUID.fromString((String) row.get("seriesId")),
                    Collectors.mapping(
                        row -> new VocabularyTag((String) row.get("code"), (String) row.get("label")),
                        Collectors.toList()
                    )
                )));
    }

    private void replaceVocabEdges(String sourceLabel, UUID sourceId, String vocabLabel, String relationshipType, List<String> codes) {
        neo4jClient.query(
                "MATCH (:" + sourceLabel + " {id: $sourceId})-[r:" + relationshipType + "]->(:" + vocabLabel + ") DELETE r")
            .bind(sourceId.toString()).to("sourceId")
            .run();

        if (!codes.isEmpty()) {
            neo4jClient.query(
                    "MATCH (src:" + sourceLabel + " {id: $sourceId}) "
                        + "UNWIND $codes AS code "
                        + "MATCH (v:" + vocabLabel + " {code: code}) "
                        + "MERGE (src)-[:" + relationshipType + "]->(v)")
                .bind(sourceId.toString()).to("sourceId")
                .bind(codes).to("codes")
                .run();
        }
    }

    private List<VocabularyTag> getTags(String sourceLabel, UUID sourceId, String relationshipType, String targetLabel) {
        return read("read " + relationshipType + " for " + sourceLabel + "=" + sourceId, () ->
            neo4jClient.query(
                    "MATCH (src:" + sourceLabel + " {id: $sourceId})-[:" + relationshipType + "]->(n:" + targetLabel + ") "
                        + "RETURN n.code AS code, n.label AS label")
                .bind(sourceId.toString()).to("sourceId")
                .fetch()
                .all()
                .stream()
                .map(row -> new VocabularyTag((String) row.get("code"), (String) row.get("label")))
                .toList());
    }

    // Full replace, not add: clears every existing relationship of this type
    // from the entity first, then recreates one per code — same "DELETE then
    // conditionally UNWIND+MERGE" shape as setHighlightedTracks. Labels/
    // relationshipType are always hardcoded call-site constants (see the
    // replace* methods above), never user input, so string-building the
    // query text is safe — Cypher has no way to parameterize a label or
    // relationship type as a bind variable.
    private void replaceTags(String entityLabel, UUID entityId, String relationshipType, String targetLabel, List<String> codes) {
        write("replace " + relationshipType + " " + entityLabel + "=" + entityId, () -> {
            neo4jClient.query(
                    "MATCH (e:" + entityLabel + " {id: $entityId})-[r:" + relationshipType + "]->(:" + targetLabel + ") "
                        + "DELETE r")
                .bind(entityId.toString()).to("entityId")
                .run();

            if (!codes.isEmpty()) {
                neo4jClient.query(
                        "MATCH (e:" + entityLabel + " {id: $entityId}) "
                            + "UNWIND $codes AS code "
                            + "MATCH (t:" + targetLabel + " {code: code}) "
                            + "MERGE (e)-[:" + relationshipType + "]->(t)")
                    .bind(entityId.toString()).to("entityId")
                    .bind(codes).to("codes")
                    .run();
            }
        });
    }

    // --- track search (see TrackSearchService) ---

    /**
     * The tracks tagged with any of the requested vocabulary codes, optionally
     * only among one album's tracks, the tracks one artist plays on (leader or
     * sideman), and/or a given set of tracks. Best tagged first, at most
     * {@code limit}.
     *
     * <p>Matching is permissive on purpose (OR, not AND): one matched code is
     * enough to be eligible, and how many matched only decides the order —
     * with ties broken by name, so the same search always returns the same
     * tracks. When {@code requestedCodes} holds no code at all, every track in
     * scope is eligible: that is how "the tracks of this album" is asked.
     *
     * <p>Instruments are the exception: a track must feature <em>every</em>
     * requested instrument to be eligible at all. A mood or a style describes
     * a track loosely, and a near miss is still a candidate; someone asking
     * for vibraphone is not served by a track without one.
     *
     * <p>Each dimension is a pattern comprehension collecting the codes that
     * actually matched, not a 0/1 flag — the caller gets to say <em>why</em> a
     * track came back. An empty list for a dimension matches nothing
     * ({@code code IN []} is never true), so "not requested" needs no guard.
     *
     * @param requestedCodes the codes to look for, per dimension; a missing
     *                       dimension is the same as an empty list
     * @param artistRole     if not {@code null}, only tracks where {@code artistId} has this
     *                       {@code PERFORMED_ON} role (LEADER, SIDEMAN)
     * @param onlyAmong      if not {@code null}, the only tracks that may come
     *                       back — how a condition the graph knows nothing
     *                       about (see {@code TrackSearchService}) is applied
     */
    public List<TaggedTrack> findTracksByTags(
        Map<VocabularyDimension, List<String>> requestedCodes, UUID albumId, UUID artistId, String artistRole,
        Collection<UUID> onlyAmong, int limit
    ) {
        List<String> onlyAmongIds = onlyAmong == null ? null : onlyAmong.stream().map(UUID::toString).toList();

        boolean anyCodeRequested = requestedCodes.values().stream().anyMatch(codes -> !codes.isEmpty());

        return read("find tracks by tags", () ->
            neo4jClient.query("""
                    MATCH (tr:Track)
                    WHERE ($albumId IS NULL OR EXISTS { (:Album {id: $albumId})-[:CONTAINS]->(tr) })
                      AND ($artistId IS NULL OR EXISTS { (:Artist {id: $artistId})-[p:PERFORMED_ON]->(tr) WHERE $artistRole IS NULL OR p.role = $artistRole })
                      AND ($onlyAmongIds IS NULL OR tr.id IN $onlyAmongIds)
                      AND ALL(code IN $instrumentCodes WHERE EXISTS { (tr)-[:FEATURES_INSTRUMENT]->(:Instrument {code: code}) })
                    WITH tr,
                        [(tr)-[:BELONGS_TO]->(s:Style) WHERE s.code IN $styleCodes | s.code] AS styleMatches,
                        [(tr)-[:EVOKES_MOOD]->(m:Mood) WHERE m.code IN $moodCodes | m.code] AS moodMatches,
                        [(tr)-[:PERFECT_FOR]->(c:Context) WHERE c.code IN $contextCodes | c.code] AS contextMatches,
                        [(tr)-[:HAS_RHYTHM]->(r:Rhythm) WHERE r.code IN $rhythmCodes | r.code] AS rhythmMatches,
                        [(tr)-[:FEATURES_INSTRUMENT]->(i:Instrument) WHERE i.code IN $instrumentCodes | i.code] AS instrumentMatches
                    WITH tr, styleMatches, moodMatches, contextMatches, rhythmMatches, instrumentMatches,
                        (size(styleMatches) + size(moodMatches) + size(contextMatches) + size(rhythmMatches) + size(instrumentMatches)) AS matchCount
                    WHERE $anyCodeRequested = false OR matchCount > 0
                    RETURN tr.id AS trackId, styleMatches, moodMatches, contextMatches, rhythmMatches, instrumentMatches
                    ORDER BY matchCount DESC, tr.name ASC
                    LIMIT $limit
                    """)
                .bind(albumId == null ? null : albumId.toString()).to("albumId")
                .bind(artistId == null ? null : artistId.toString()).to("artistId")
                .bind(artistRole).to("artistRole")
                .bind(onlyAmongIds).to("onlyAmongIds")
                .bind(requestedCodes.getOrDefault(VocabularyDimension.STYLE, List.of())).to("styleCodes")
                .bind(requestedCodes.getOrDefault(VocabularyDimension.MOOD, List.of())).to("moodCodes")
                .bind(requestedCodes.getOrDefault(VocabularyDimension.CONTEXT, List.of())).to("contextCodes")
                .bind(requestedCodes.getOrDefault(VocabularyDimension.RHYTHM, List.of())).to("rhythmCodes")
                .bind(requestedCodes.getOrDefault(VocabularyDimension.INSTRUMENT, List.of())).to("instrumentCodes")
                .bind(anyCodeRequested).to("anyCodeRequested")
                .bind(limit).to("limit")
                .fetch()
                .all()
                .stream()
                .map(GraphService::toTaggedTrack)
                .toList());
    }

    /**
     * How {@code artistId} is credited on each of {@code trackIds} — the
     * {@code PERFORMED_ON} role, such as LEADER or SIDEMAN. A track they are
     * not credited on is simply missing from the map.
     */
    public Map<UUID, String> findArtistRolesOnTracks(UUID artistId, Collection<UUID> trackIds) {
        List<String> ids = trackIds.stream().map(UUID::toString).toList();
        return read("read roles of artist=" + artistId + " on tracks", () ->
            neo4jClient.query("""
                    MATCH (:Artist {id: $artistId})-[p:PERFORMED_ON]->(tr:Track)
                    WHERE tr.id IN $trackIds AND p.role IS NOT NULL
                    RETURN tr.id AS trackId, p.role AS role
                    """)
                .bind(artistId.toString()).to("artistId")
                .bind(ids).to("trackIds")
                .fetch()
                .all()
                .stream()
                .collect(Collectors.toMap(
                    row -> UUID.fromString((String) row.get("trackId")),
                    row -> (String) row.get("role"),
                    (first, second) -> first
                )));
    }

    /**
     * Who recorded with {@code artistId}: every artist credited on at least one
     * of the same tracks, those with the most tracks together first. For each,
     * the shared tracks with their own credit, and how many other tracks they
     * play on — where to follow them next.
     *
     * @param limit at most this many collaborators
     * @return the collaborators; empty if the artist has none or does not exist
     */
    @SuppressWarnings("unchecked")
    public List<ArtistCollaborator> findCollaborators(UUID artistId, int limit) {
        return read("find collaborators of artist=" + artistId, () ->
            neo4jClient.query("""
                    MATCH (a:Artist {id: $artistId})-[:PERFORMED_ON]->(t:Track)<-[p:PERFORMED_ON]-(b:Artist)
                    WHERE b <> a
                    WITH a, b, collect({trackId: t.id, trackName: t.name, role: p.role, instruments: p.instruments}) AS shared
                    RETURN b.id AS artistId, b.name AS artistName, shared,
                           COUNT { (b)-[:PERFORMED_ON]->(other:Track) WHERE NOT (a)-[:PERFORMED_ON]->(other) } AS otherTracks
                    ORDER BY size(shared) DESC, artistName ASC
                    LIMIT $limit
                    """)
                .bind(artistId.toString()).to("artistId")
                .bind(limit).to("limit")
                .fetch()
                .all()
                .stream()
                .map(row -> new ArtistCollaborator(
                    UUID.fromString((String) row.get("artistId")),
                    (String) row.get("artistName"),
                    ((List<Map<String, Object>>) row.get("shared")).stream()
                        .map(track -> new ArtistCollaborator.SharedTrack(
                            UUID.fromString((String) track.get("trackId")),
                            (String) track.get("trackName"),
                            (String) track.get("role"),
                            track.get("instruments") == null ? List.of() : (List<String>) track.get("instruments")
                        ))
                        .toList(),
                    ((Number) row.get("otherTracks")).intValue()
                ))
                .toList());
    }

    /**
     * For each vocabulary dimension, how many of {@code trackIds} carry each
     * tag, most common first. A tag no track carries is left out. Node labels
     * name the dimension (Style, Mood, ...), which also keeps a track's
     * BELONGS_TO a Playlist out of the styles.
     */
    public Map<VocabularyDimension, List<TagCount>> countTagsAmong(Collection<UUID> trackIds) {
        List<String> ids = trackIds.stream().map(UUID::toString).toList();
        Map<VocabularyDimension, List<TagCount>> counts = new EnumMap<>(VocabularyDimension.class);
        read("count tags among tracks", () ->
            neo4jClient.query("""
                    MATCH (tr:Track)-->(tag)
                    WHERE tr.id IN $trackIds AND (tag:Style OR tag:Mood OR tag:Context OR tag:Rhythm OR tag:Instrument)
                    RETURN toUpper(head(labels(tag))) AS dimension, tag.code AS code, count(DISTINCT tr) AS tracks
                    ORDER BY tracks DESC, code ASC
                    """)
                .bind(ids).to("trackIds")
                .fetch()
                .all())
            .forEach(row -> counts
                .computeIfAbsent(VocabularyDimension.valueOf((String) row.get("dimension")), dimension -> new ArrayList<>())
                .add(new TagCount((String) row.get("code"), ((Number) row.get("tracks")).intValue())));
        return counts;
    }

    /**
     * Every artist credited on {@code trackIds}, with how many they lead and
     * how many they play on as a sideman — the most-led first.
     */
    public List<ArtistCredits> countArtistCreditsAmong(Collection<UUID> trackIds) {
        List<String> ids = trackIds.stream().map(UUID::toString).toList();
        return read("count artist credits among tracks", () ->
            neo4jClient.query("""
                    MATCH (a:Artist)-[p:PERFORMED_ON]->(tr:Track)
                    WHERE tr.id IN $trackIds
                    WITH a, count(DISTINCT CASE WHEN p.role = 'LEADER' THEN tr END) AS asLeader,
                            count(DISTINCT CASE WHEN p.role = 'SIDEMAN' THEN tr END) AS asSideman
                    RETURN a.id AS artistId, a.name AS artistName, asLeader, asSideman
                    ORDER BY asLeader DESC, asSideman DESC, artistName ASC
                    """)
                .bind(ids).to("trackIds")
                .fetch()
                .all()
                .stream()
                .map(row -> new ArtistCredits(
                    UUID.fromString((String) row.get("artistId")),
                    (String) row.get("artistName"),
                    ((Number) row.get("asLeader")).intValue(),
                    ((Number) row.get("asSideman")).intValue()
                ))
                .toList());
    }

    /**
     * Records what a user told the agent they like or dislike, as a {@code
     * LIKES} or {@code DISLIKES} edge from their {@code User} node, and removes
     * the opposite edge if there was one: the latest thing they said wins.
     * Recording the same thing again only refreshes when it was said.
     *
     * @param target the target's id (track, artist) or vocabulary code (tags)
     * @return false if there is no such node in the graph, so nothing was recorded
     */
    public boolean recordTaste(UUID userId, TastePolarity polarity, TasteTargetType type, String target) {
        // Label, key and relationship types come from enums, never from the model's input,
        // so splicing them into the query is safe; the values themselves are bound.
        String query = """
            MATCH (t:%s {%s: $target})
            MERGE (u:User {id: $userId})
            WITH u, t
            OPTIONAL MATCH (u)-[old:%s]->(t)
            DELETE old
            MERGE (u)-[r:%s]->(t)
            SET r.at = datetime()
            RETURN count(r) AS recorded
            """.formatted(type.label(), type.key(), polarity.opposite().name(), polarity.name());
        return writeReturning("record " + polarity + " " + type + "=" + target + " for user=" + userId, () ->
            neo4jClient.query(query)
                .bind(target).to("target")
                .bind(userId.toString()).to("userId")
                .fetch()
                .one()
                .map(row -> ((Number) row.get("recorded")).longValue() > 0)
                .orElse(false));
    }

    /**
     * Forgets what the user told the agent about a target, whether they liked
     * or disliked it: removes the {@code LIKES} or {@code DISLIKES} edge from
     * their {@code User} node.
     *
     * @param target the target's id (track, artist) or vocabulary code (tags)
     * @return false if nothing was known about it, so nothing was forgotten
     */
    public boolean forgetTaste(UUID userId, TasteTargetType type, String target) {
        // Label and key come from the enum, never from the model's input; the values are bound.
        String query = """
            MATCH (:User {id: $userId})-[r:LIKES|DISLIKES]->(:%s {%s: $target})
            DELETE r
            RETURN count(*) AS forgotten
            """.formatted(type.label(), type.key());
        return writeReturning("forget " + type + "=" + target + " for user=" + userId, () ->
            neo4jClient.query(query)
                .bind(target).to("target")
                .bind(userId.toString()).to("userId")
                .fetch()
                .one()
                .map(row -> ((Number) row.get("forgotten")).longValue() > 0)
                .orElse(false));
    }

    /**
     * For each of {@code candidateIds} that carries at least one of the
     * requested codes in every dimension asked for, how it connects to {@code
     * seedTrackIds}: the musicians and tags they share. Also returns the
     * candidate's own artists and tags, so the caller can match them against
     * what the user said they like or dislike.
     *
     * @param requiredCodes per dimension, the codes a candidate must carry at least
     *                      one of; a missing or empty dimension does not filter
     */
    @SuppressWarnings("unchecked")
    public List<TasteConnections> findTasteConnections(
        Collection<UUID> candidateIds, Collection<UUID> seedTrackIds, Map<VocabularyDimension, List<String>> requiredCodes
    ) {
        List<String> tagLabels = Arrays.stream(TasteTargetType.values())
            .filter(type -> !type.isCatalogEntity())
            .map(TasteTargetType::label)
            .toList();
        return read("find taste connections", () ->
            neo4jClient.query("""
                    MATCH (c:Track) WHERE c.id IN $candidateIds
                      AND (size($styleCodes) = 0 OR EXISTS { (c)-[:BELONGS_TO]->(x:Style) WHERE x.code IN $styleCodes })
                      AND (size($moodCodes) = 0 OR EXISTS { (c)-[:EVOKES_MOOD]->(x:Mood) WHERE x.code IN $moodCodes })
                      AND (size($contextCodes) = 0 OR EXISTS { (c)-[:PERFECT_FOR]->(x:Context) WHERE x.code IN $contextCodes })
                      AND (size($rhythmCodes) = 0 OR EXISTS { (c)-[:HAS_RHYTHM]->(x:Rhythm) WHERE x.code IN $rhythmCodes })
                      AND (size($instrumentCodes) = 0 OR EXISTS { (c)-[:FEATURES_INSTRUMENT]->(x:Instrument) WHERE x.code IN $instrumentCodes })
                    RETURN c.id AS trackId, c.name AS trackName,
                      [(s:Track)<-[:PERFORMED_ON]-(a:Artist)-[:PERFORMED_ON]->(c) WHERE s.id IN $seedIds AND s <> c
                        | {artistId: a.id, artistName: a.name, viaId: s.id, viaName: s.name}] AS sharedMusicians,
                      [(s:Track)-[r]->(t)<-[r2]-(c) WHERE s.id IN $seedIds AND s <> c AND type(r) = type(r2)
                          AND labels(t)[0] IN $tagLabels
                        | {label: labels(t)[0], code: t.code, name: t.label, viaId: s.id, viaName: s.name}] AS sharedTags,
                      [(a:Artist)-[:PERFORMED_ON]->(c) | {id: a.id, name: a.name}] AS artists,
                      [(c)-->(t) WHERE labels(t)[0] IN $tagLabels | {label: labels(t)[0], code: t.code, name: t.label}] AS tags
                    """)
                .bind(candidateIds.stream().map(UUID::toString).toList()).to("candidateIds")
                .bind(seedTrackIds.stream().map(UUID::toString).toList()).to("seedIds")
                .bind(tagLabels).to("tagLabels")
                .bind(requiredCodes.getOrDefault(VocabularyDimension.STYLE, List.of())).to("styleCodes")
                .bind(requiredCodes.getOrDefault(VocabularyDimension.MOOD, List.of())).to("moodCodes")
                .bind(requiredCodes.getOrDefault(VocabularyDimension.CONTEXT, List.of())).to("contextCodes")
                .bind(requiredCodes.getOrDefault(VocabularyDimension.RHYTHM, List.of())).to("rhythmCodes")
                .bind(requiredCodes.getOrDefault(VocabularyDimension.INSTRUMENT, List.of())).to("instrumentCodes")
                .fetch()
                .all()
                .stream()
                .map(row -> new TasteConnections(
                    UUID.fromString((String) row.get("trackId")),
                    (String) row.get("trackName"),
                    ((List<Map<String, Object>>) row.get("sharedMusicians")).stream()
                        .map(m -> new TasteConnections.SharedMusician(
                            UUID.fromString((String) m.get("artistId")), (String) m.get("artistName"),
                            UUID.fromString((String) m.get("viaId")), (String) m.get("viaName")))
                        .toList(),
                    ((List<Map<String, Object>>) row.get("sharedTags")).stream()
                        .map(t -> new TasteConnections.SharedTag(
                            TasteTargetType.fromLabel((String) t.get("label")), (String) t.get("code"), (String) t.get("name"),
                            UUID.fromString((String) t.get("viaId")), (String) t.get("viaName")))
                        .toList(),
                    ((List<Map<String, Object>>) row.get("artists")).stream()
                        .map(a -> new TasteConnections.Artist(UUID.fromString((String) a.get("id")), (String) a.get("name")))
                        .toList(),
                    ((List<Map<String, Object>>) row.get("tags")).stream()
                        .map(t -> new TasteConnections.Tag(
                            TasteTargetType.fromLabel((String) t.get("label")), (String) t.get("code"), (String) t.get("name")))
                        .toList()
                ))
                .toList());
    }

    /**
     * Everything the user told the agent they like or dislike ({@link
     * #recordTaste}), most recently said first, capped at {@code limit}.
     * Empty if they have no User node or have told it nothing yet.
     */
    public List<LearnedTaste> findLearnedTaste(UUID userId, int limit) {
        List<String> labels = Arrays.stream(TasteTargetType.values()).map(TasteTargetType::label).toList();
        return read("find learned taste of user=" + userId, () ->
            neo4jClient.query("""
                    MATCH (:User {id: $userId})-[r:LIKES|DISLIKES]->(t)
                    WITH r, t, [l IN labels(t) WHERE l IN $labels][0] AS label
                    WHERE label IS NOT NULL
                    RETURN type(r) AS polarity, label,
                           coalesce(t.id, t.code) AS target, coalesce(t.name, t.label) AS name,
                           toString(date(r.at)) AS saidOn
                    ORDER BY r.at DESC
                    LIMIT $limit
                    """)
                .bind(userId.toString()).to("userId")
                .bind(labels).to("labels")
                .bind(limit).to("limit")
                .fetch()
                .all()
                .stream()
                .map(row -> new LearnedTaste(
                    TastePolarity.valueOf((String) row.get("polarity")),
                    TasteTargetType.fromLabel((String) row.get("label")),
                    (String) row.get("target"),
                    (String) row.get("name"),
                    LocalDate.parse((String) row.get("saidOn"))
                ))
                .toList());
    }

    /** One {@link #findTracksByTags} row; keeps only the dimensions that matched something. */
    private static TaggedTrack toTaggedTrack(Map<String, Object> row) {
        Map<VocabularyDimension, List<String>> matchedTags = new EnumMap<>(VocabularyDimension.class);
        putIfMatched(matchedTags, VocabularyDimension.STYLE, row.get("styleMatches"));
        putIfMatched(matchedTags, VocabularyDimension.MOOD, row.get("moodMatches"));
        putIfMatched(matchedTags, VocabularyDimension.CONTEXT, row.get("contextMatches"));
        putIfMatched(matchedTags, VocabularyDimension.RHYTHM, row.get("rhythmMatches"));
        putIfMatched(matchedTags, VocabularyDimension.INSTRUMENT, row.get("instrumentMatches"));
        return new TaggedTrack(UUID.fromString((String) row.get("trackId")), matchedTags);
    }

    /**
     * The one place the unchecked {@code Object -> List<String>} cast happens:
     * {@code rawCodes} is a row column bound from a Cypher list comprehension,
     * always a list of code strings.
     */
    @SuppressWarnings("unchecked")
    private static void putIfMatched(Map<VocabularyDimension, List<String>> matchedTags, VocabularyDimension dimension, Object rawCodes) {
        List<String> codes = (List<String>) rawCodes;
        if (!codes.isEmpty()) {
            matchedTags.put(dimension, codes);
        }
    }

    private void write(String description, Runnable action) {
        try {
            action.run();
        } catch (Exception ex) {
            log.error("Neo4j write failed: {}", description, ex);
            throw new GraphWriteException("Neo4j write failed: " + description, ex);
        }
    }

    /** {@link #write}, for a write whose result the caller needs. */
    private <T> T writeReturning(String description, Supplier<T> action) {
        try {
            return action.get();
        } catch (Exception ex) {
            log.error("Neo4j write failed: {}", description, ex);
            throw new GraphWriteException("Neo4j write failed: " + description, ex);
        }
    }

    private <T> T read(String description, Supplier<T> action) {
        try {
            return action.get();
        } catch (Exception ex) {
            log.error("Neo4j read failed: {}", description, ex);
            throw new GraphWriteException("Neo4j read failed: " + description, ex);
        }
    }

    public void createUserNode(UUID userId) {
        write("create User node id=" + userId, () ->
            neo4jClient.query("MERGE (u:User {id: $id})")
                .bind(userId.toString()).to("id")
                .run());
    }
}
