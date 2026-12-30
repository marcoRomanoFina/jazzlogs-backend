package com.jazzlogs.backend.tracksearch;

import java.util.Collection;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pgvector.PGvector;

import com.jazzlogs.backend.editorial.BlockContentCategory;
import com.jazzlogs.backend.editorial.EditorialBlockRepository;
import com.jazzlogs.backend.editorial.EditorialBlockRepository.ClosestPassageRow;
import com.jazzlogs.backend.editorial.TrackEditorialRepository;
import com.jazzlogs.backend.embedding.EmbeddingService;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.TagCount;
import com.jazzlogs.backend.graph.TaggedTrack;
import com.jazzlogs.backend.graph.VocabularyDimension;
import com.jazzlogs.backend.listen.ListenService;
import com.jazzlogs.backend.track.TrackRepository;
import com.jazzlogs.backend.track.TrackRepository.TrackCardRow;
import com.jazzlogs.backend.trackrating.TrackRatingRepository;
import com.jazzlogs.backend.trackrating.TrackRatingRepository.UserRating;
import com.jazzlogs.backend.tracksearch.TrackCandidate.Passage;

import lombok.AllArgsConstructor;

/**
 * Finds tracks worth recommending. One search, two ways of knowing a track,
 * each used for what it is good at:
 * <ul>
 *   <li>the <b>graph</b> knows how a track is tagged and who plays on it — it
 *       decides which tracks are <em>eligible</em>, together with the track's
 *       own levels (energy, accessibility, mood intensity), which live in
 *       Postgres and are applied as a restriction on what the graph may
 *       return;</li>
 *   <li>the <b>logs</b> know what was actually written about it — a search
 *       phrase is compared against them to decide the <em>order</em>.</li>
 * </ul>
 * So tags, levels and scope narrow the catalog down to a pool, and the phrase,
 * when there is one, ranks that pool by meaning. With no phrase, the pool
 * keeps the graph's own order (most tags matched first); with only a phrase,
 * the whole catalog is ranked by meaning.
 *
 * <p>Ranking by meaning is semantic search over the logs' blocks: the phrase
 * is embedded and each track is scored by its closest block. Within a pool
 * that is done exactly; across the whole catalog it goes through the vector
 * index, so neither path gets slower as the catalog grows.
 *
 * <p>Asked for only what the user rated, the pool is their rated tracks and
 * their rating has the last word on the order: highest first, whatever else
 * ranked them.
 */
@Service
@AllArgsConstructor
public class TrackSearchService {

    /** How many tagged tracks are kept as the pool a phrase then ranks — wide enough that ranking by meaning has real choices. */
    static final int POOL_SIZE = 30;

    /**
     * How many candidates a search returns. The caller picks one and the list
     * is already ranked, so the right track is near the top or not there: five
     * leaves room to pass over one already recommended or already heard
     * without handing back so many that none gets weighed properly.
     */
    static final int MAX_CANDIDATES = 5;

    /**
     * How many of the nearest blocks the vector index shortlists when a phrase
     * is ranked against the whole catalog. A log has half a dozen blocks that
     * can all land in it, so this is well over {@link #MAX_CANDIDATES} times
     * that — see {@code EditorialBlockRepository#findClosestPassages}.
     */
    static final int INDEX_SHORTLIST = 100;

    /** The role a track.s own leader is credited with on {@code PERFORMED_ON}. */
    private static final String LEADER = "LEADER";

    private final GraphService graphService;
    private final EditorialBlockRepository editorialBlockRepository;
    private final TrackRepository trackRepository;
    private final EmbeddingService embeddingService;
    private final ListenService listenService;
    private final TrackRatingRepository trackRatingRepository;
    private final TrackEditorialRepository trackEditorialRepository;

    /**
     * @param userId who the search is for — to mark what they have listened to and rated, and
     *               to know which tracks are theirs when only rated ones are asked for
     * @return up to {@link #MAX_CANDIDATES} tracks, best match first; empty if nothing matched
     * @throws IllegalArgumentException if {@code criteria} has nothing to search by
     */
    @Transactional(readOnly = true)
    public List<TrackCandidate> search(TrackSearchCriteria criteria, UUID userId) {
        if (criteria.isEmpty()) {
            throw new IllegalArgumentException("Nothing to search by: give tags, levels, an album or artist, or a phrase to look for");
        }
        Map<UUID, BigDecimal> ratings = trackRatingRepository.findRatingsByUserId(userId).stream()
            .collect(Collectors.toMap(UserRating::getTrackId, UserRating::getRating));
        List<TrackCandidate> candidates = describe(rank(criteria, ratings), userId, ratings);
        return criteria.artistId() == null ? candidates : withArtistRoles(candidates, criteria.artistId());
    }

    /**
     * The requested tags that no logged track carries, as codes. For an empty
     * result: they are valid vocabulary, but the catalog has nothing with
     * them yet, so loosening the search one tag at a time can't help — they
     * have to go. Only worth asking when a search came back empty.
     */
    @Transactional(readOnly = true)
    public List<String> requestedTagsNoLogCarries(TrackSearchCriteria criteria) {
        if (!criteria.hasTags()) {
            return List.of();
        }
        Map<VocabularyDimension, List<TagCount>> inCatalog = graphService.countTagsAmong(trackEditorialRepository.findAllTrackIds());
        return criteria.tagCodes().entrySet().stream()
            .flatMap(requested -> {
                Set<String> carried = inCatalog.getOrDefault(requested.getKey(), List.of()).stream()
                    .map(TagCount::code)
                    .collect(Collectors.toSet());
                return requested.getValue().stream().filter(code -> !carried.contains(code));
            })
            .toList();
    }

    // --- ranking: which tracks, in what order, and why ---

    private List<Ranked> rank(TrackSearchCriteria criteria, Map<UUID, BigDecimal> ratings) {
        if (!criteria.narrowsTheCatalog()) {
            return closestPassages(criteria.lookingFor()).stream().map(Ranked::byMeaning).toList();
        }

        List<TaggedTrack> pool = pool(criteria, ratings.keySet());
        // Sorting is stable, so tracks rated the same keep the order they had.
        Comparator<UUID> highestRatedFirst = Comparator.comparing(ratings::get, Comparator.reverseOrder());
        if (pool.isEmpty() || !criteria.hasPhrase()) {
            var tracks = pool.stream();
            if (criteria.onlyRated()) {
                tracks = tracks.sorted(Comparator.comparing(TaggedTrack::trackId, highestRatedFirst));
            }
            return tracks.limit(MAX_CANDIDATES).map(Ranked::byTags).toList();
        }

        Map<UUID, TaggedTrack> pooled = pool.stream().collect(Collectors.toMap(TaggedTrack::trackId, Function.identity()));
        var ranked = closestPassagesAmong(criteria.lookingFor(), pooled.keySet()).stream()
            .map(row -> new Ranked(row.getTrackId(), pooled.get(row.getTrackId()).matchedTags(), toPassage(row)));
        if (criteria.onlyRated()) {
            ranked = ranked.sorted(Comparator.comparing(Ranked::trackId, highestRatedFirst));
        }
        return ranked.toList();
    }

    /**
     * The eligible tracks, best tagged first: what the graph returns once the
     * levels and the user's ratings, if asked for, have said which tracks it
     * may choose from.
     */
    private List<TaggedTrack> pool(TrackSearchCriteria criteria, Set<UUID> rated) {
        if (criteria.onlyRated() && rated.isEmpty()) {
            return List.of();
        }
        Collection<UUID> onlyAmong = criteria.onlyRated() ? rated : null;
        List<UUID> atTheLevels = null;
        if (criteria.hasLevels()) {
            atTheLevels = trackRepository.findIdsByLevels(
                nameOf(criteria.energy()), nameOf(criteria.accessibility()), nameOf(criteria.moodIntensity())
            );
            if (atTheLevels.isEmpty()) {
                return List.of();
            }
        }
        if (atTheLevels != null) {
            Set<UUID> both = new HashSet<>(atTheLevels);
            if (onlyAmong != null) {
                both.retainAll(onlyAmong);
            }
            onlyAmong = both;
        }
        if (onlyAmong != null && onlyAmong.isEmpty()) {
            return List.of();
        }
        // Every rated track is fetched, not just a pool's worth: their rating, not the tags, decides the top.
        int size = criteria.onlyRated() ? Math.max(POOL_SIZE, onlyAmong.size()) : POOL_SIZE;
        return graphService.findTracksByTags(
            criteria.tagCodes(), criteria.albumId(), criteria.artistId(), nameOf(criteria.artistRole()), onlyAmong, size
        );
    }

    private static String nameOf(Enum<?> value) {
        return value == null ? null : value.name();
    }

    /** Whole catalog: approximate, through the vector index, so it stays fast however many logs there are. */
    private List<ClosestPassageRow> closestPassages(String phrase) {
        editorialBlockRepository.widenVectorIndexSearch(INDEX_SHORTLIST);
        return editorialBlockRepository.findClosestPassages(embed(phrase), INDEX_SHORTLIST, MAX_CANDIDATES);
    }

    /** A known set of tracks: exact, since the set is already small. */
    private List<ClosestPassageRow> closestPassagesAmong(String phrase, Collection<UUID> trackIds) {
        return editorialBlockRepository.findClosestPassagesAmong(embed(phrase), trackIds, MAX_CANDIDATES);
    }

    /** The phrase as the pgvector literal the passage queries compare against. */
    private String embed(String phrase) {
        return new PGvector(embeddingService.embed(phrase)).getValue();
    }

    private static Passage toPassage(ClosestPassageRow row) {
        double similarity = Math.round(row.getSimilarity() * 100) / 100.0;
        return new Passage(BlockContentCategory.valueOf(row.getCategory()), row.getText(), similarity);
    }

    // --- describing: what the caller needs to know about each ranked track ---

    /**
     * Two batched lookups for the whole result, whatever its size. A ranked
     * track with no row of its own (still in the graph, gone from the
     * catalog) is dropped rather than returned half-described.
     */
    private List<TrackCandidate> describe(List<Ranked> ranked, UUID userId, Map<UUID, BigDecimal> ratings) {
        if (ranked.isEmpty()) {
            return List.of();
        }
        List<UUID> trackIds = ranked.stream().map(Ranked::trackId).toList();
        Map<UUID, TrackCardRow> cards = trackRepository.findCards(trackIds).stream()
            .collect(Collectors.toMap(TrackCardRow::getId, Function.identity()));
        Set<UUID> listened = listenService.getListenedTrackIds(userId, trackIds);

        return ranked.stream()
            .filter(track -> cards.containsKey(track.trackId()))
            .map(track -> toCandidate(
                track, cards.get(track.trackId()), listened.contains(track.trackId()), ratings.get(track.trackId())
            ))
            .toList();
    }

    private static TrackCandidate toCandidate(Ranked track, TrackCardRow card, boolean alreadyListened, BigDecimal rating) {
        return new TrackCandidate(
            track.trackId(),
            card.getName(),
            card.getArtistFullName(),
            card.getAlbumName(),
            new TrackCandidate.Profile(
                card.getVocalProfile(), card.getEnergy(), card.getAccessibility(),
                card.getMoodIntensity(), card.getTempoFeel(), card.getCompositionType()
            ),
            track.matchedTags(),
            track.closestPassage(),
            alreadyListened,
            null,
            rating == null ? null : rating.doubleValue()
        );
    }

    /**
     * For a search scoped to an artist: says how they are credited on each
     * track, and puts the tracks they lead first — their own records before
     * the ones they play on. The ranking is kept within each group.
     */
    private List<TrackCandidate> withArtistRoles(List<TrackCandidate> candidates, UUID artistId) {
        if (candidates.isEmpty()) {
            return candidates;
        }
        Map<UUID, String> roles = graphService.findArtistRolesOnTracks(
            artistId, candidates.stream().map(TrackCandidate::entityId).toList()
        );
        return candidates.stream()
            .map(c -> new TrackCandidate(
                c.entityId(), c.entityName(), c.artistFullName(), c.album(), c.profile(),
                c.matchedTags(), c.closestPassage(), c.alreadyListened(), roles.get(c.entityId()), c.yourRating()
            ))
            .sorted(Comparator.comparing(c -> !LEADER.equals(c.artistRole())))
            .toList();
    }

    /** A track's place in the result and the evidence for it, before it is looked up for display. */
    private record Ranked(UUID trackId, Map<VocabularyDimension, List<String>> matchedTags, Passage closestPassage) {

        Ranked {
            Objects.requireNonNull(trackId);
        }

        static Ranked byTags(TaggedTrack tagged) {
            return new Ranked(tagged.trackId(), tagged.matchedTags(), null);
        }

        static Ranked byMeaning(ClosestPassageRow row) {
            return new Ranked(row.getTrackId(), Map.of(), toPassage(row));
        }
    }
}
