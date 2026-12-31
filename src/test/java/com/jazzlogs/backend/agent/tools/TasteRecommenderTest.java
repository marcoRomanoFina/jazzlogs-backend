package com.jazzlogs.backend.agent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.jazzlogs.backend.agent.tools.TasteRecommender.Reason;
import com.jazzlogs.backend.agent.tools.TasteRecommender.Recommendation;
import com.jazzlogs.backend.agent.tools.TasteRecommender.Recommendations;
import com.jazzlogs.backend.agent.tools.TasteRecommender.Seed;
import com.jazzlogs.backend.editorial.TrackEditorialRepository;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.LearnedTaste;
import com.jazzlogs.backend.graph.TastePolarity;
import com.jazzlogs.backend.graph.TasteConnections;
import com.jazzlogs.backend.graph.TasteConnections.Artist;
import com.jazzlogs.backend.graph.TasteConnections.SharedMusician;
import com.jazzlogs.backend.graph.TasteConnections.SharedTag;
import com.jazzlogs.backend.graph.TasteConnections.Tag;
import com.jazzlogs.backend.graph.TasteTargetType;
import com.jazzlogs.backend.graph.VocabularyDimension;
import com.jazzlogs.backend.track.TrackRepository;
import com.jazzlogs.backend.track.TrackRepository.UserTrackActivityRow;

// The traversal is GraphService's Cypher (checked by hand against the graph);
// here it is a mock, and these cover what is decided in Java: the seeds, what
// is left out, and how the paths are weighed.
@ExtendWith(MockitoExtension.class)
class TasteRecommenderTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID FAVOURITE = UUID.randomUUID();
    private static final UUID LISTENED = UUID.randomUUID();
    private static final UUID SAVED = UUID.randomUUID();
    private static final UUID FRESH = UUID.randomUUID();

    @Mock
    private TrackRepository trackRepository;

    @Mock
    private TrackEditorialRepository trackEditorialRepository;

    @Mock
    private GraphService graphService;

    private TasteRecommender recommender;

    @BeforeEach
    void setUp() {
        recommender = new TasteRecommender(trackRepository, trackEditorialRepository, graphService);
    }

    @Test
    @SuppressWarnings("unchecked")
    void favouritesSeed_andWhatTheyHeardIsLeftOut() {
        when(trackRepository.findUserActivity(USER_ID, TasteRecommender.MAX_ACTIVITY)).thenReturn(List.of(
            activity(FAVOURITE, true, "4.5", false),
            activity(LISTENED, true, null, false),
            activity(SAVED, false, null, true)
        ));
        when(trackEditorialRepository.findAllTrackIds()).thenReturn(List.of(FAVOURITE, LISTENED, SAVED, FRESH));

        recommender.recommend(USER_ID, Map.of());

        ArgumentCaptor<Collection<UUID>> candidates = ArgumentCaptor.forClass(Collection.class);
        ArgumentCaptor<Collection<UUID>> seeds = ArgumentCaptor.forClass(Collection.class);
        verify(graphService).findTasteConnections(candidates.capture(), seeds.capture(), any());
        assertThat(candidates.getValue()).containsExactlyInAnyOrder(SAVED, FRESH);
        assertThat(seeds.getValue()).containsExactly(FAVOURITE);
    }

    @Test
    void nothingToStartFrom_skipsTheGraph() {
        Recommendations result = recommender.recommend(USER_ID, Map.of());

        assertThat(result.hasTaste()).isFalse();
        verify(graphService, never()).findTasteConnections(anyCollection(), anyCollection(), any());
    }

    @Test
    void sharedMusicianOutweighsASharedTag_andPicksComeBestFirst() {
        UUID other = UUID.randomUUID();
        when(trackRepository.findUserActivity(eq(USER_ID), anyInt())).thenReturn(List.of(activity(FAVOURITE, true, "5.0", false)));
        when(trackEditorialRepository.findAllTrackIds()).thenReturn(List.of(FRESH, other));
        when(graphService.findTasteConnections(anyCollection(), anyCollection(), any())).thenReturn(List.of(
            connections(other, "Tag Only", List.of(), List.of(sharedTag(TasteTargetType.MOOD, "WARM", "Warm")), List.of(), List.of()),
            connections(FRESH, "Same Pianist", List.of(new SharedMusician(UUID.randomUUID(), "Herbie Hancock", FAVOURITE, "Maiden Voyage")),
                List.of(), List.of(), List.of())
        ));

        Recommendations result = recommender.recommend(USER_ID, Map.of());
        List<Recommendation> picks = result.picks();

        assertThat(picks).extracting(Recommendation::entityName).containsExactly("Same Pianist", "Tag Only");
        Reason reason = picks.get(0).reasons().get(0);
        assertThat(reason.kind()).isEqualTo("SHARED_MUSICIAN");
        assertThat(reason.via()).isEqualTo("Maiden Voyage");
        // Why it is theirs is said once, not on every reason.
        assertThat(result.seeds()).containsExactly(new Seed("Maiden Voyage", "they rated it 5"));
    }

    @Test
    void whatTheyToldTheAgent_addsAndSubtracts() {
        UUID artistId = UUID.randomUUID();
        List<LearnedTaste> learned = List.of(
            said(TastePolarity.LIKES, TasteTargetType.ARTIST, artistId.toString()),
            said(TastePolarity.DISLIKES, TasteTargetType.STYLE, "FREE_JAZZ")
        );
        TasteConnections c = connections(FRESH, "Mixed", List.of(), List.of(),
            List.of(new Artist(artistId, "Ornette Coleman")), List.of(new Tag(TasteTargetType.STYLE, "FREE_JAZZ", "Free Jazz")));

        Recommendation pick = TasteRecommender.score(c, learned, false, Set.of(), ANY_TAG_IS_RARE);

        assertThat(pick.score()).isEqualTo(TasteRecommender.LIKED_ARTIST - TasteRecommender.LIKED_TAG);
        assertThat(pick.reasons()).extracting(Reason::kind).containsExactly("DISLIKED_STYLE", "LIKED_ARTIST");
    }

    // Every pick carries what was asked for, so it says nothing about their taste.
    @Test
    void theRequestedTag_isNeverAReason() {
        TasteConnections c = connections(FRESH, "Coffee", List.of(),
            List.of(sharedTag(TasteTargetType.CONTEXT, "MORNING_COFFEE", "Morning Coffee")), List.of(), List.of());

        Recommendation pick = TasteRecommender.score(c, List.of(), false, Set.of("CONTEXT:MORNING_COFFEE"), ANY_TAG_IS_RARE);

        assertThat(pick.score()).isZero();
        assertThat(pick.reasons()).isEmpty();
    }

    // Hard bop on nearly every log says little about taste; a mood two logs carry says a lot.
    @Test
    void aTagNearlyEveryLogCarries_addsAlmostNothing() {
        TasteConnections c = connections(FRESH, "Common", List.of(),
            List.of(sharedTag(TasteTargetType.STYLE, "HARD_BOP", "Hard Bop")), List.of(), List.of());

        Recommendation pick = TasteRecommender.score(c, List.of(), false, Set.of(),
            key -> TasteRecommender.rarity(14, 19));

        assertThat(pick.score()).isLessThan(0.2);
    }

    @Test
    void aPileOfSharedTags_neverOutweighsOneSharedMusician() {
        List<SharedTag> manyMoods = List.of(
            sharedTag(TasteTargetType.MOOD, "WARM", "Warm"), sharedTag(TasteTargetType.MOOD, "ELEGANT", "Elegant"),
            sharedTag(TasteTargetType.MOOD, "UPLIFTING", "Uplifting"), sharedTag(TasteTargetType.MOOD, "CONFIDENT", "Confident"),
            sharedTag(TasteTargetType.STYLE, "HARD_BOP", "Hard Bop")
        );
        TasteConnections moods = connections(FRESH, "Moods", List.of(), manyMoods, List.of(), List.of());
        TasteConnections pianist = connections(UUID.randomUUID(), "Pianist",
            List.of(new SharedMusician(UUID.randomUUID(), "Herbie Hancock", FAVOURITE, "Maiden Voyage")), List.of(), List.of(), List.of());

        double moodsScore = TasteRecommender.score(moods, List.of(), false, Set.of(), ANY_TAG_IS_RARE).score();
        double pianistScore = TasteRecommender.score(pianist, List.of(), false, Set.of(), ANY_TAG_IS_RARE).score();

        assertThat(moodsScore).isEqualTo(TasteRecommender.SHARED_TAGS_CAP).isLessThan(pianistScore);
    }

    @Test
    void theRequestIsPassedToTheGraphAsAFilter() {
        when(graphService.findLearnedTaste(USER_ID, UserTasteReader.MAX_LEARNED)).thenReturn(List.of(
            said(TastePolarity.LIKES, TasteTargetType.MOOD, "WARM")
        ));
        when(trackEditorialRepository.findAllTrackIds()).thenReturn(List.of(FRESH));
        Map<VocabularyDimension, List<String>> request = Map.of(VocabularyDimension.CONTEXT, List.of("COOKING"));

        recommender.recommend(USER_ID, request);

        verify(graphService).findTasteConnections(List.of(FRESH), Set.of(), request);
    }

    /** Every tag as rare as can be, so a test about something else gets full weights. */
    private static final java.util.function.ToDoubleFunction<String> ANY_TAG_IS_RARE = key -> 1.0;

    private static TasteConnections connections(
        UUID id, String name, List<SharedMusician> musicians, List<SharedTag> sharedTags, List<Artist> artists, List<Tag> tags
    ) {
        return new TasteConnections(id, name, musicians, sharedTags, artists, tags);
    }

    private static SharedTag sharedTag(TasteTargetType type, String code, String name) {
        return new SharedTag(type, code, name, FAVOURITE, "Maiden Voyage");
    }

    private static LearnedTaste said(TastePolarity polarity, TasteTargetType type, String target) {
        return new LearnedTaste(polarity, type, target, target, LocalDate.of(2026, 12, 29));
    }

    private static UserTrackActivityRow activity(UUID trackId, boolean listened, String rating, boolean saved) {
        return new UserTrackActivityRow() {
            public UUID getTrackId() { return trackId; }
            public boolean getListened() { return listened; }
            public BigDecimal getRating() { return rating == null ? null : new BigDecimal(rating); }
            public boolean getSavedForLater() { return saved; }
            public Instant getLastActivityAt() { return Instant.now(); }
            public long getTotalTracks() { return 3; }
        };
    }
}
