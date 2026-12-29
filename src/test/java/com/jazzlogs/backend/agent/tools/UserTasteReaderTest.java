package com.jazzlogs.backend.agent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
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

import com.jazzlogs.backend.agent.tools.UserTasteReader.TrackActivity;
import com.jazzlogs.backend.agent.tools.UserTasteReader.UserTaste;
import com.jazzlogs.backend.album.Album;
import com.jazzlogs.backend.album.AlbumRepository;
import com.jazzlogs.backend.artist.Artist;
import com.jazzlogs.backend.artist.ArtistRepository;
import com.jazzlogs.backend.editorial.BlockContentCategory;
import com.jazzlogs.backend.editorial.EditorialBlockType;
import com.jazzlogs.backend.editorial.EditorialService;
import com.jazzlogs.backend.editorial.TrackEditorialRepository;
import com.jazzlogs.backend.editorial.dto.BlockRequest;
import com.jazzlogs.backend.editorial.dto.TrackEditorialRequest;
import com.jazzlogs.backend.embedding.EmbeddingService;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.LearnedTaste;
import com.jazzlogs.backend.graph.TastePolarity;
import com.jazzlogs.backend.graph.TasteTargetType;
import com.jazzlogs.backend.like.LikeService;
import com.jazzlogs.backend.like.LikeableEntityType;
import com.jazzlogs.backend.listen.ListenService;
import com.jazzlogs.backend.saveditem.SaveableEntityType;
import com.jazzlogs.backend.saveditem.SavedItem;
import com.jazzlogs.backend.saveditem.SavedItemId;
import com.jazzlogs.backend.saveditem.SavedItemRepository;
import com.jazzlogs.backend.track.Track;
import com.jazzlogs.backend.track.TrackRepository;
import com.jazzlogs.backend.trackrating.TrackRating;
import com.jazzlogs.backend.trackrating.TrackRatingRepository;
import com.jazzlogs.backend.user.User;
import com.jazzlogs.backend.user.UserRepository;

// Against the real database: the reader's whole job is one native query joining
// listens, likes, ratings and saved items, which a mock would not test.
// The graph aggregates are mocked — they are GraphService's, checked on their own.
@SpringBootTest
@Transactional
class UserTasteReaderTest {

    @Autowired
    private UserTasteReader userTasteReader;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TrackRepository trackRepository;

    @Autowired
    private AlbumRepository albumRepository;

    @Autowired
    private ArtistRepository artistRepository;

    @Autowired
    private EditorialService editorialService;

    @Autowired
    private TrackEditorialRepository trackEditorialRepository;

    @Autowired
    private ListenService listenService;

    @Autowired
    private LikeService likeService;

    @Autowired
    private TrackRatingRepository trackRatingRepository;

    @Autowired
    private SavedItemRepository savedItemRepository;

    @MockitoBean
    private GraphService graphService;

    @MockitoBean
    private EmbeddingService embeddingService;

    private static final int EMBEDDING_DIMENSIONS = 1536;

    private User user;

    @BeforeEach
    void setUp() {
        user = persistUser();
        // Saving a log embeds its blocks; any vector will do, nothing here searches by meaning.
        when(embeddingService.embedBatch(anyList())).thenAnswer(call ->
            call.<List<String>>getArgument(0).stream().map(text -> new float[EMBEDDING_DIMENSIONS]).toList());
        when(graphService.countTagsAmong(anyCollection())).thenReturn(Map.of());
        when(graphService.countArtistCreditsAmong(anyCollection())).thenReturn(List.of());
    }

    @Test
    @SuppressWarnings("unchecked")
    void collectsEverySignal_andReadsTasteFromTheFavourites() {
        Track liked = persistTrackWithLog("Liked Log");
        Track rated = persistTrackWithLog("Rated High");
        Track listened = persistTrackWithLog("Just Listened");
        Track ratedLow = persistTrackWithLog("Rated Low");
        Track someoneElses = persistTrackWithLog("Someone Else's");

        listenService.markTrackListened(user.getId(), liked.getId());
        likeService.addLike(user.getId(), LikeableEntityType.EDITORIAL, trackEditorialRepository.findByTrackId(liked.getId()).orElseThrow().getId());
        trackRatingRepository.save(new TrackRating(user, rated, new BigDecimal("4.5")));
        listenService.markTrackListened(user.getId(), listened.getId());
        savedItemRepository.save(new SavedItem(new SavedItemId(user.getId(), SaveableEntityType.TRACK, listened.getId())));
        trackRatingRepository.save(new TrackRating(user, ratedLow, new BigDecimal("2.0")));
        listenService.markTrackListened(persistUser().getId(), someoneElses.getId());

        UserTaste taste = userTasteReader.read(user.getId());

        assertThat(taste.totalTracks()).isEqualTo(4);
        assertThat(taste.tracks()).extracting(TrackActivity::entityName)
            .containsExactlyInAnyOrder("Liked Log", "Rated High", "Just Listened", "Rated Low");
        TrackActivity likedActivity = activity(taste, "Liked Log");
        assertThat(likedActivity.listened()).isTrue();
        assertThat(likedActivity.likedLog()).isTrue();
        TrackActivity ratedActivity = activity(taste, "Rated High");
        assertThat(ratedActivity.rating()).isEqualTo(4.5);
        assertThat(activity(taste, "Just Listened").savedForLater()).isTrue();

        assertThat(taste.tasteBasedOn()).isEqualTo("FAVOURITES");
        ArgumentCaptor<Collection<UUID>> basis = ArgumentCaptor.forClass(Collection.class);
        verify(graphService).countTagsAmong(basis.capture());
        assertThat(basis.getValue()).containsExactlyInAnyOrder(liked.getId(), rated.getId());
    }

    @Test
    void noFavourites_readsTasteFromWhatTheyListenedTo() {
        Track listened = persistTrackWithLog("Only Listened");
        listenService.markTrackListened(user.getId(), listened.getId());

        UserTaste taste = userTasteReader.read(user.getId());

        assertThat(taste.tasteBasedOn()).isEqualTo("LISTENED");
    }

    @Test
    void noActivity_isEmpty_withoutAskingTheGraph() {
        UserTaste taste = userTasteReader.read(user.getId());

        assertThat(taste.totalTracks()).isZero();
        assertThat(taste.tracks()).isEmpty();
        assertThat(taste.tasteBasedOn()).isNull();
        verify(graphService, never()).countTagsAmong(anyCollection());
    }

    // What they said comes from the graph alone, so it shows up even before
    // they have done anything in the app.
    @Test
    void whatTheyToldTheAgent_isReturnedEvenWithoutActivity() {
        LearnedTaste dislike = new LearnedTaste(
            TastePolarity.DISLIKES, TasteTargetType.STYLE, "FREE_JAZZ", "Free Jazz", LocalDate.of(2026, 12, 19)
        );
        when(graphService.findLearnedTaste(user.getId(), UserTasteReader.MAX_LEARNED)).thenReturn(List.of(dislike));

        UserTaste taste = userTasteReader.read(user.getId());

        assertThat(taste.learned()).containsExactly(dislike);
        assertThat(taste.totalTracks()).isZero();
    }

    private static TrackActivity activity(UserTaste taste, String name) {
        return taste.tracks().stream().filter(t -> t.entityName().equals(name)).findFirst().orElseThrow();
    }

    private User persistUser() {
        return userRepository.save(new User(UUID.randomUUID(), "taste-" + UUID.randomUUID() + "@example.com"));
    }

    // Log numbers are unique, and these run alongside the real catalogue's.
    private int nextLogNumber = 9511;

    private Track persistTrackWithLog(String name) {
        Artist lead = artistRepository.save(new Artist("Taste Lead", null, null, null));
        Album album = albumRepository.save(new Album(List.of(lead), "Taste Album", null, null, null, 1961, 1));
        Track track = trackRepository.save(new Track(album, null, name, null, null, null, null, null, null, null, null, null));
        editorialService.upsertTrackEditorial(track.getId(), new TrackEditorialRequest(
            name + " Log", nextLogNumber++, "dek",
            List.of(new BlockRequest(EditorialBlockType.PARA, null, "plain", BlockContentCategory.MOOD_AND_ATMOSPHERE))
        ));
        return track;
    }
}
