package com.jazzlogs.backend.tracksearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import com.jazzlogs.backend.album.Album;
import com.jazzlogs.backend.album.AlbumRepository;
import com.jazzlogs.backend.album.Level;
import com.jazzlogs.backend.artist.Artist;
import com.jazzlogs.backend.artist.ArtistRepository;
import com.jazzlogs.backend.editorial.BlockContentCategory;
import com.jazzlogs.backend.editorial.EditorialBlockType;
import com.jazzlogs.backend.editorial.EditorialService;
import com.jazzlogs.backend.editorial.dto.BlockRequest;
import com.jazzlogs.backend.editorial.dto.TrackEditorialRequest;
import com.jazzlogs.backend.embedding.EmbeddingService;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.TagCount;
import com.jazzlogs.backend.graph.TaggedTrack;
import com.jazzlogs.backend.graph.VocabularyDimension;
import com.jazzlogs.backend.listen.ListenService;
import com.jazzlogs.backend.track.PerformanceRole;
import com.jazzlogs.backend.track.Track;
import com.jazzlogs.backend.track.TrackRepository;
import com.jazzlogs.backend.trackrating.TrackRating;
import com.jazzlogs.backend.trackrating.TrackRatingRepository;
import com.jazzlogs.backend.user.User;
import com.jazzlogs.backend.user.UserRepository;
import com.jazzlogs.backend.vocabulary.MoodVocabulary;

// The graph and the embedding model are mocked — which tracks are tagged how
// and what a phrase "means" are theirs to decide, and are set up by hand here.
// Everything on the Postgres side is real: the passage ranking and the track
// cards are native SQL that only a real database can vouch for.
//
// Meaning is faked with two orthogonal directions: a block whose text says
// "nocturne" points one way, anything else the other, and the search phrase
// points the "nocturne" way — so a nocturne block scores 1.0 and the rest 0.0.
@SpringBootTest
@Transactional
class TrackSearchServiceTest {

    private static final int DIMENSIONS = 1536;
    private static final String PHRASE = "something for the small hours";

    @Autowired
    private TrackSearchService trackSearchService;

    @Autowired
    private TrackRepository trackRepository;

    @Autowired
    private AlbumRepository albumRepository;

    @Autowired
    private ArtistRepository artistRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private EditorialService editorialService;

    @Autowired
    private ListenService listenService;

    @Autowired
    private TrackRatingRepository trackRatingRepository;

    @MockitoBean
    private GraphService graphService;

    @MockitoBean
    private EmbeddingService embeddingService;

    private UUID userId;

    @BeforeEach
    void setUp() {
        userId = userRepository.save(new User("user_" + UUID.randomUUID(), "searcher-" + UUID.randomUUID() + "@example.com")).getId();
        when(embeddingService.embedBatch(anyList())).thenAnswer(call ->
            call.<List<String>>getArgument(0).stream().map(text -> direction(text.contains("nocturne") ? 0 : 1)).toList());
        when(embeddingService.embed(PHRASE)).thenReturn(direction(0));
    }

    @Test
    void nothingToSearchBy_isRejected() {
        TrackSearchCriteria empty = new TrackSearchCriteria(null, null, null, null, null, null, null, null, null, null, null, "   ", false);

        assertThatThrownBy(() -> trackSearchService.search(empty, userId)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void tagsOnly_keepsTheGraphsOrder_andNeverEmbedsAnything() {
        Track first = persistTrackWithLog("Tagged First", "plain");
        Track second = persistTrackWithLog("Tagged Second", "plain");
        Map<VocabularyDimension, List<String>> relaxed = Map.of(VocabularyDimension.MOOD, List.of("RELAXED"));
        when(graphService.findTracksByTags(any(), eq(null), eq(null), any(), eq(null), anyInt()))
            .thenReturn(List.of(new TaggedTrack(first.getId(), relaxed), new TaggedTrack(second.getId(), relaxed)));

        List<TrackCandidate> result = trackSearchService.search(moods(null, MoodVocabulary.RELAXED), userId);

        assertThat(result).extracting(TrackCandidate::entityName).containsExactly("Tagged First", "Tagged Second");
        assertThat(result.get(0).matchedTags()).isEqualTo(relaxed);
        assertThat(result.get(0).closestPassage()).isNull();
        assertThat(result.get(0).artistFullName()).isEqualTo("Search Lead, Search Co-Lead");
        assertThat(result.get(0).album()).isEqualTo("Search Album");
        verify(embeddingService, never()).embed(any());
    }

    @Test
    void tagsAndPhrase_rankTheTaggedPoolByMeaning() {
        Track plain = persistTrackWithLog("Tagged Plain", "plain");
        Track nocturne = persistTrackWithLog("Tagged Nocturne", "a nocturne");
        Track outsideThePool = persistTrackWithLog("Untagged Nocturne", "a nocturne");
        Map<VocabularyDimension, List<String>> relaxed = Map.of(VocabularyDimension.MOOD, List.of("RELAXED"));
        // The graph puts the plain one first; meaning should overturn that.
        when(graphService.findTracksByTags(any(), eq(null), eq(null), any(), eq(null), anyInt()))
            .thenReturn(List.of(new TaggedTrack(plain.getId(), relaxed), new TaggedTrack(nocturne.getId(), relaxed)));

        List<TrackCandidate> result = trackSearchService.search(moods(PHRASE, MoodVocabulary.RELAXED), userId);

        assertThat(result).extracting(TrackCandidate::entityName).containsExactly("Tagged Nocturne", "Tagged Plain");
        assertThat(result).extracting(TrackCandidate::entityId).doesNotContain(outsideThePool.getId());
        assertThat(result.get(0).closestPassage().text()).isEqualTo("a nocturne");
        assertThat(result.get(0).closestPassage().category()).isEqualTo(BlockContentCategory.MOOD_AND_ATMOSPHERE);
        assertThat(result.get(0).closestPassage().similarity()).isEqualTo(1.0);
        assertThat(result.get(0).matchedTags()).isEqualTo(relaxed);
    }

    @Test
    void phraseOnly_ranksTheWholeCatalog_withoutAskingTheGraph() {
        Track nocturne = persistTrackWithLog("Catalog Nocturne", "a nocturne");

        List<TrackCandidate> result = trackSearchService.search(moods(PHRASE), userId);

        // Real logs live in this database too, but none of them points exactly the phrase's way.
        assertThat(result.get(0).entityId()).isEqualTo(nocturne.getId());
        assertThat(result.get(0).matchedTags()).isEmpty();
        assertThat(result).hasSizeLessThanOrEqualTo(TrackSearchService.MAX_CANDIDATES);
        verify(graphService, never()).findTracksByTags(any(), any(), any(), any(), any(), anyInt());
    }

    @Test
    void aLogMatchingInSeveralBlocks_isStillOneCandidate() {
        Track track = persistTrack("Two Nocturnes");
        editorialService.upsertTrackEditorial(track.getId(), new TrackEditorialRequest(
            "Two Nocturnes Log", 9301, "dek",
            List.of(
                new BlockRequest(EditorialBlockType.LEAD, null, "first nocturne", BlockContentCategory.HOOK),
                new BlockRequest(EditorialBlockType.PARA, null, "second nocturne", BlockContentCategory.CONTEXT)
            )
        ));

        List<TrackCandidate> result = trackSearchService.search(moods(PHRASE), userId);

        assertThat(result).extracting(TrackCandidate::entityId).containsOnlyOnce(track.getId());
    }

    @Test
    void quoteBlocks_areNeverWhatATrackMatchesOn() {
        Track track = persistTrack("Quoted Nocturne");
        editorialService.upsertTrackEditorial(track.getId(), new TrackEditorialRequest(
            "Quoted Nocturne Log", 9302, "dek",
            List.of(
                new BlockRequest(EditorialBlockType.QUOTE, null, "a nocturne, said someone", BlockContentCategory.MOOD_AND_ATMOSPHERE),
                new BlockRequest(EditorialBlockType.PARA, null, "plain", BlockContentCategory.CONTEXT)
            )
        ));
        when(graphService.findTracksByTags(any(), eq(null), eq(null), any(), eq(null), anyInt()))
            .thenReturn(List.of(new TaggedTrack(track.getId(), Map.of())));

        List<TrackCandidate> result = trackSearchService.search(moods(PHRASE, MoodVocabulary.RELAXED), userId);

        // The quote is the block that points the phrase's way, and it is ignored: the plain paragraph is all that is left.
        assertThat(result.get(0).closestPassage().text()).isEqualTo("plain");
        assertThat(result.get(0).closestPassage().similarity()).isEqualTo(0.0);
    }

    @Test
    void scopeOnly_returnsTheScopesTracks() {
        Track track = persistTrackWithLog("Scoped Track", "plain");
        UUID albumId = track.getAlbum().getId();
        when(graphService.findTracksByTags(any(), eq(albumId), eq(null), any(), eq(null), anyInt()))
            .thenReturn(List.of(new TaggedTrack(track.getId(), Map.of())));

        List<TrackCandidate> result = trackSearchService.search(
            new TrackSearchCriteria(null, null, null, null, null, null, null, null, albumId, null, null, null, false), userId
        );

        assertThat(result).extracting(TrackCandidate::entityName).containsExactly("Scoped Track");
    }

    @Test
    void artistScope_saysTheirRoleOnEachTrack_andPutsTheTracksTheyLeadFirst() {
        Track sideman = persistTrackWithLog("As Sideman", "plain");
        Track leader = persistTrackWithLog("As Leader", "plain");
        UUID artistId = UUID.randomUUID();
        when(graphService.findTracksByTags(any(), eq(null), eq(artistId), any(), eq(null), anyInt()))
            .thenReturn(List.of(new TaggedTrack(sideman.getId(), Map.of()), new TaggedTrack(leader.getId(), Map.of())));
        when(graphService.findArtistRolesOnTracks(eq(artistId), anyList()))
            .thenReturn(Map.of(sideman.getId(), "SIDEMAN", leader.getId(), "LEADER"));

        List<TrackCandidate> result = trackSearchService.search(
            new TrackSearchCriteria(null, null, null, null, null, null, null, null, null, artistId, null, null, false), userId
        );

        assertThat(result).extracting(TrackCandidate::entityName).containsExactly("As Leader", "As Sideman");
        assertThat(result).extracting(TrackCandidate::artistRole).containsExactly("LEADER", "SIDEMAN");
    }

    @Test
    void artistRole_isAskedOfTheGraph_soItFiltersBeforeTheCut() {
        Track leader = persistTrackWithLog("Only As Leader", "plain");
        UUID artistId = UUID.randomUUID();
        when(graphService.findTracksByTags(any(), eq(null), eq(artistId), eq("LEADER"), eq(null), anyInt()))
            .thenReturn(List.of(new TaggedTrack(leader.getId(), Map.of())));
        when(graphService.findArtistRolesOnTracks(eq(artistId), anyList())).thenReturn(Map.of(leader.getId(), "LEADER"));

        List<TrackCandidate> result = trackSearchService.search(
            new TrackSearchCriteria(null, null, null, null, null, null, null, null, null, artistId, PerformanceRole.LEADER, null, false),
            userId
        );

        assertThat(result).extracting(TrackCandidate::entityName).containsExactly("Only As Leader");
    }

    @Test
    void artistRoleWithoutAnArtist_isRejected() {
        assertThatThrownBy(() -> new TrackSearchCriteria(
            null, null, null, null, null, null, null, null, null, null, PerformanceRole.LEADER, "something", false
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void noArtistScope_leavesTheRoleOut() {
        Track track = persistTrackWithLog("Unscoped", "plain");
        UUID albumId = track.getAlbum().getId();
        when(graphService.findTracksByTags(any(), eq(albumId), eq(null), any(), eq(null), anyInt()))
            .thenReturn(List.of(new TaggedTrack(track.getId(), Map.of())));

        List<TrackCandidate> result = trackSearchService.search(
            new TrackSearchCriteria(null, null, null, null, null, null, null, null, albumId, null, null, null, false), userId
        );

        assertThat(result.get(0).artistRole()).isNull();
        verify(graphService, never()).findArtistRolesOnTracks(any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void levels_restrictWhatTheGraphMayReturn() {
        Track quiet = persistTrackWithLog("Low Energy", "plain", Level.LOW);
        Track loud = persistTrackWithLog("High Energy", "plain", Level.HIGH);
        when(graphService.findTracksByTags(any(), eq(null), eq(null), any(), any(), anyInt()))
            .thenReturn(List.of(new TaggedTrack(quiet.getId(), Map.of())));

        List<TrackCandidate> result = trackSearchService.search(
            new TrackSearchCriteria(null, null, null, null, null, Level.LOW, null, null, null, null, null, null, false), userId
        );

        assertThat(result).extracting(TrackCandidate::entityName).containsExactly("Low Energy");
        ArgumentCaptor<Collection<UUID>> onlyAmong = ArgumentCaptor.forClass(Collection.class);
        verify(graphService).findTracksByTags(any(), eq(null), eq(null), any(), onlyAmong.capture(), anyInt());
        assertThat(onlyAmong.getValue()).contains(quiet.getId()).doesNotContain(loud.getId());
    }

    @Test
    void marksWhatTheUserAlreadyListenedTo_withoutHidingIt() {
        Track heard = persistTrackWithLog("Already Heard", "plain");
        Track fresh = persistTrackWithLog("Never Heard", "plain");
        listenService.markTrackListened(userId, heard.getId());
        when(graphService.findTracksByTags(any(), eq(null), eq(null), any(), eq(null), anyInt()))
            .thenReturn(List.of(new TaggedTrack(heard.getId(), Map.of()), new TaggedTrack(fresh.getId(), Map.of())));

        List<TrackCandidate> result = trackSearchService.search(moods(null, MoodVocabulary.RELAXED), userId);

        assertThat(result).extracting(TrackCandidate::alreadyListened).containsExactly(true, false);
    }

    @Test
    void aTrackTheGraphKnowsButTheCatalogDoesNot_isLeftOut() {
        Track real = persistTrackWithLog("Still Here", "plain");
        when(graphService.findTracksByTags(any(), eq(null), eq(null), any(), eq(null), anyInt()))
            .thenReturn(List.of(new TaggedTrack(UUID.randomUUID(), Map.of()), new TaggedTrack(real.getId(), Map.of())));

        List<TrackCandidate> result = trackSearchService.search(moods(null, MoodVocabulary.RELAXED), userId);

        assertThat(result).extracting(TrackCandidate::entityName).containsExactly("Still Here");
    }

    @Test
    void requestedTagsNoLogCarries_areTheOnesMissingFromEveryLog() {
        when(graphService.countTagsAmong(anyCollection())).thenReturn(Map.of(
            VocabularyDimension.MOOD, List.of(new TagCount("RELAXED", 3))
        ));
        TrackSearchCriteria criteria = new TrackSearchCriteria(
            null, List.of(MoodVocabulary.RELAXED, MoodVocabulary.MELANCHOLIC), null, null, null,
            null, null, null, null, null, null, null, false
        );

        assertThat(trackSearchService.requestedTagsNoLogCarries(criteria)).containsExactly("MELANCHOLIC");
    }

    @Test
    @SuppressWarnings("unchecked")
    void onlyRated_searchesTheirRatedTracks_highestFirst() {
        Track good = persistTrackWithLog("Rated Four", "plain");
        Track best = persistTrackWithLog("Rated Five", "plain");
        Track unrated = persistTrackWithLog("Not Rated", "plain");
        User user = userRepository.findById(userId).orElseThrow();
        trackRatingRepository.save(new TrackRating(user, good, new BigDecimal("4.0")));
        trackRatingRepository.save(new TrackRating(user, best, new BigDecimal("5.0")));
        // The graph's own order puts the lower rated one first; the rating must win.
        when(graphService.findTracksByTags(any(), eq(null), eq(null), any(), any(), anyInt()))
            .thenReturn(List.of(new TaggedTrack(good.getId(), Map.of()), new TaggedTrack(best.getId(), Map.of())));

        List<TrackCandidate> result = trackSearchService.search(
            new TrackSearchCriteria(null, null, null, null, null, null, null, null, null, null, null, null, true), userId
        );

        assertThat(result).extracting(TrackCandidate::entityName).containsExactly("Rated Five", "Rated Four");
        assertThat(result).extracting(TrackCandidate::yourRating).containsExactly(5.0, 4.0);
        ArgumentCaptor<Collection<UUID>> onlyAmong = ArgumentCaptor.forClass(Collection.class);
        verify(graphService).findTracksByTags(any(), eq(null), eq(null), any(), onlyAmong.capture(), anyInt());
        assertThat(onlyAmong.getValue()).containsExactlyInAnyOrder(good.getId(), best.getId()).doesNotContain(unrated.getId());
    }

    @Test
    void onlyRated_withNothingRated_isEmpty_withoutAskingTheGraph() {
        List<TrackCandidate> result = trackSearchService.search(
            new TrackSearchCriteria(null, null, null, null, null, null, null, null, null, null, null, null, true), userId
        );

        assertThat(result).isEmpty();
        verify(graphService, never()).findTracksByTags(any(), any(), any(), any(), any(), anyInt());
    }

    private static TrackSearchCriteria moods(String lookingFor, MoodVocabulary... moods) {
        return new TrackSearchCriteria(null, List.of(moods), null, null, null, null, null, null, null, null, null, lookingFor, false);
    }

    /** A unit vector along one axis — two different axes are as unrelated as two meanings can be. */
    private static float[] direction(int axis) {
        float[] vector = new float[DIMENSIONS];
        vector[axis] = 1f;
        return vector;
    }

    // Log numbers are unique, and these run alongside the real catalogue's.
    private int nextLogNumber = 9311;

    private Track persistTrackWithLog(String name, String blockText) {
        return persistTrackWithLog(name, blockText, null);
    }

    private Track persistTrackWithLog(String name, String blockText, Level energy) {
        Track track = persistTrack(name, energy);
        editorialService.upsertTrackEditorial(track.getId(), new TrackEditorialRequest(
            name + " Log", nextLogNumber++, "dek",
            List.of(new BlockRequest(EditorialBlockType.PARA, null, blockText, BlockContentCategory.MOOD_AND_ATMOSPHERE))
        ));
        return track;
    }

    private Track persistTrack(String name) {
        return persistTrack(name, null);
    }

    private Track persistTrack(String name, Level energy) {
        Artist lead = artistRepository.save(new Artist("Search Lead", null, null, null));
        Artist coLead = artistRepository.save(new Artist("Search Co-Lead", null, null, null));
        Album album = albumRepository.save(new Album(List.of(lead, coLead), "Search Album", null, null, null, 1961, 1));
        return trackRepository.save(new Track(album, null, name, null, null, null, null, energy, null, null, null, null));
    }
}
