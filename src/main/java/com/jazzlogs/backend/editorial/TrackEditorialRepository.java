package com.jazzlogs.backend.editorial;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.jazzlogs.backend.like.LikeableRepository;

public interface TrackEditorialRepository extends LikeableRepository<TrackEditorial> {

    Optional<TrackEditorial> findByTrackId(UUID trackId);

    Optional<TrackEditorial> findFirstByOrderByCreatedAtDesc();

    boolean existsByTrackId(UUID trackId);

    // Atomic UPDATE, not read-modify-save — two concurrent likes must not race
    // and lose an increment.
    @Modifying
    @Query("UPDATE TrackEditorial te SET te.likeCount = te.likeCount + 1 WHERE te.id = :id")
    void incrementLikeCount(@Param("id") UUID entityId);

    @Modifying
    @Query("UPDATE TrackEditorial te SET te.likeCount = GREATEST(te.likeCount - 1, 0) WHERE te.id = :id")
    void decrementLikeCount(@Param("id") UUID entityId);

    @Query("SELECT te.likeCount FROM TrackEditorial te WHERE te.id = :id")
    Optional<Integer> findLikeCount(@Param("id") UUID entityId);

    /**
     * The archive's free-form search/browse listing — {@code pattern} is a
     * lowercased {@code "%...%"} substring, matched against either the
     * editorial's own title or its track's name; {@code null} means no
     * filter. No {@code type} filter anymore —
     * track is the only kind of editorial left. {@code artistName} is only
     * the album's first-credited artist ({@code alb.artists[0]}, the
     * {@code @OrderColumn}-indexed element) — a lean card, not the full
     * credited list {@code TrackDetailDto}/{@code AlbumSummaryDto} carry.
     */
    @Query(
        value = """
            SELECT new com.jazzlogs.backend.editorial.TrackEditorialCatalogueRow(
                te.id, t.id, t.name, t.durationMs, t.spotifyUrl, te.coverImageUrl, alb.name, alb.id, alb.artists[0].name,
                te.title, te.logNumber, te.dek, te.createdAt, te.likeCount
            )
            FROM TrackEditorial te
            JOIN te.track t
            JOIN t.album alb
            WHERE (:pattern IS NULL OR LOWER(te.title) LIKE :pattern OR LOWER(t.name) LIKE :pattern)
            """,
        countQuery = """
            SELECT COUNT(te)
            FROM TrackEditorial te
            JOIN te.track t
            WHERE (:pattern IS NULL OR LOWER(te.title) LIKE :pattern OR LOWER(t.name) LIKE :pattern)
            """
    )
    Page<TrackEditorialCatalogueRow> searchCatalogue(
        @Param("pattern") String pattern,
        Pageable pageable
    );

    /**
     * The same catalogue row {@link #searchCatalogue} lists, for the logs of
     * specific tracks — what a recommended track's card is built from.
     */
    @Query("""
        SELECT new com.jazzlogs.backend.editorial.TrackEditorialCatalogueRow(
            te.id, t.id, t.name, t.durationMs, t.spotifyUrl, te.coverImageUrl, alb.name, alb.id, alb.artists[0].name,
                te.title, te.logNumber, te.dek, te.createdAt, te.likeCount
        )
        FROM TrackEditorial te
        JOIN te.track t
        JOIN t.album alb
        WHERE t.id IN :trackIds
        """)
    List<TrackEditorialCatalogueRow> findCatalogueRowsByTrackIds(@Param("trackIds") Collection<UUID> trackIds);

    /**
     * Backs "Featured Tracks" — {@code Track#featured}, not {@code
     * Editorial#featurated} (that one's the single hero slot, this is up
     * to {@code TrackService.MAX_FEATURED_TRACKS}). The inner joins mean a
     * featured track with no editorial yet silently doesn't appear here —
     * an admin-workflow concern, not something this query guards against.
     */
    @Query("""
        SELECT new com.jazzlogs.backend.editorial.FeaturedTrackRow(
            te.id, te.title, te.logNumber, te.dek,
            t.id, t.name, te.coverImageUrl, alb.name, alb.artists[0].name, te.createdAt, te.likeCount
        )
        FROM TrackEditorial te
        JOIN te.track t
        JOIN t.album alb
        WHERE t.featured = true
        ORDER BY te.createdAt DESC
        """)
    List<FeaturedTrackRow> findFeatured();

    /** The newest editorials, newest first — {@code pageable} caps how many come back, it is not a real page (no count query, no total). */
    @Query("""
        SELECT new com.jazzlogs.backend.editorial.EditorialTrackSummaryRow(
            te.id, te.title, te.logNumber, te.dek,
            t.id, t.name, te.coverImageUrl, alb.name, alb.artists[0].name, te.createdAt, te.likeCount
        )
        FROM TrackEditorial te
        JOIN te.track t
        JOIN t.album alb
        ORDER BY te.createdAt DESC
        """)
    List<EditorialTrackSummaryRow> findRecent(Pageable pageable);

    /** The highest-numbered editorials, highest first — {@code pageable} caps how many come back, it is not a real page. */
    @Query("""
        SELECT new com.jazzlogs.backend.editorial.EditorialTrackSummaryRow(
            te.id, te.title, te.logNumber, te.dek,
            t.id, t.name, te.coverImageUrl, alb.name, alb.artists[0].name, te.createdAt, te.likeCount
        )
        FROM TrackEditorial te
        JOIN te.track t
        JOIN t.album alb
        ORDER BY te.logNumber DESC
        """)
    List<EditorialTrackSummaryRow> findHighestLogNumbers(Pageable pageable);

    /** The track of every log — what the catalog is, for counting it. */
    @Query("SELECT te.track.id FROM TrackEditorial te")
    List<UUID> findAllTrackIds();

    boolean existsByLogNumber(int logNumber);

    /** The editorials numbered {@code from} to {@code to}, both included, in log-number order. */
    @Query("""
        SELECT new com.jazzlogs.backend.editorial.EditorialTrackSummaryRow(
            te.id, te.title, te.logNumber, te.dek,
            t.id, t.name, te.coverImageUrl, alb.name, alb.artists[0].name, te.createdAt, te.likeCount
        )
        FROM TrackEditorial te
        JOIN te.track t
        JOIN t.album alb
        WHERE te.logNumber BETWEEN :from AND :to
        ORDER BY te.logNumber
        """)
    List<EditorialTrackSummaryRow> findByLogNumberBetween(@Param("from") int from, @Param("to") int to);
}
