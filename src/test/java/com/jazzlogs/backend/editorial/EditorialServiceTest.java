package com.jazzlogs.backend.editorial;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import jakarta.persistence.EntityManager;

import com.jazzlogs.backend.artist.Artist;
import com.jazzlogs.backend.artist.ArtistRepository;
import com.jazzlogs.backend.album.Album;
import com.jazzlogs.backend.album.AlbumRepository;
import com.jazzlogs.backend.editorial.dto.BlockRequest;
import com.jazzlogs.backend.editorial.dto.EditorialTrackSummaryDto;
import com.jazzlogs.backend.editorial.dto.FeaturedTrackDto;
import com.jazzlogs.backend.editorial.dto.LatestEditorialDto;
import com.jazzlogs.backend.editorial.dto.TrackEditorialCatalogueDto;
import com.jazzlogs.backend.editorial.dto.TrackEditorialRequest;
import com.jazzlogs.backend.embedding.EmbeddingService;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.like.LikeService;
import com.jazzlogs.backend.like.LikeableEntityType;
import com.jazzlogs.backend.storage.ImageStorageService;
import com.jazzlogs.backend.track.Track;
import com.jazzlogs.backend.track.TrackRepository;

@SpringBootTest
@Transactional
class EditorialServiceTest {

    @Autowired
    private EditorialService editorialService;

    @Autowired
    private ArtistRepository artistRepository;

    @Autowired
    private AlbumRepository albumRepository;

    @Autowired
    private TrackRepository trackRepository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private TrackEditorialRepository trackEditorialRepository;

    @Autowired
    private LikeService likeService;

    @MockitoBean
    private GraphService graphService;

    @MockitoBean
    private ImageStorageService imageStorageService;

    @MockitoBean
    private EmbeddingService embeddingService;

    @Test
    void upsertTrackEditorial_persists() {
        Track track = persistTrack("Test Track");

        TrackEditorialRequest request = new TrackEditorialRequest("A Title", 9101, "A dek", List.of());

        TrackEditorial saved = editorialService.upsertTrackEditorial(track.getId(), request);

        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getTitle()).isEqualTo("A Title");
    }

    @Test
    void upsertTrackEditorial_rejectsDuplicateTitleAcrossDifferentTracks() {
        Track trackA = persistTrack("Unique Title Track A");
        Track trackB = persistTrack("Unique Title Track B");
        editorialService.upsertTrackEditorial(
            trackA.getId(), new TrackEditorialRequest("Duplicate Title Test", 9102, "dek", List.of())
        );

        ResponseStatusException ex = catchThrowableOfType(
            ResponseStatusException.class,
            () -> editorialService.upsertTrackEditorial(
                trackB.getId(), new TrackEditorialRequest("Duplicate Title Test", 9103, "dek", List.of())
            )
        );

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void upsertTrackEditorial_rejectsALogNumberAnotherLogAlreadyHas() {
        Track trackA = persistTrack("Unique Log Number Track A");
        Track trackB = persistTrack("Unique Log Number Track B");
        editorialService.upsertTrackEditorial(
            trackA.getId(), new TrackEditorialRequest("First Log With 9116", 9116, "dek", List.of())
        );

        ResponseStatusException ex = catchThrowableOfType(
            ResponseStatusException.class,
            () -> editorialService.upsertTrackEditorial(
                trackB.getId(), new TrackEditorialRequest("Second Log With 9116", 9116, "dek", List.of())
            )
        );

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(ex.getReason()).isEqualTo("Another editorial already uses this log number");
    }

    @Test
    void upsertTrackEditorial_allowsReSavingWithItsOwnUnchangedTitle() {
        Track track = persistTrack("Resave Title Track");
        editorialService.upsertTrackEditorial(
            track.getId(), new TrackEditorialRequest("Resave Same Title", 9104, "dek", List.of())
        );

        TrackEditorial resaved = editorialService.upsertTrackEditorial(
            track.getId(), new TrackEditorialRequest("Resave Same Title", 9104, "new dek", List.of())
        );

        assertThat(resaved.getDek()).isEqualTo("new dek");
    }

    @Test
    void upsertTrackEditorial_embedsBlocksWithTrackAlbumArtistMetadata() {
        Album album = persistAlbum("Metadata Test Album");
        Track track = trackRepository.save(new Track(
            album, null, "Metadata Test Track", null, null, null, null, null, null, null, null, null
        ));
        when(embeddingService.embedBatch(List.of("Some editorial prose."))).thenReturn(List.of(new float[] {0.1f}));

        BlockRequest block = new BlockRequest(EditorialBlockType.PARA, null, "Some editorial prose.", BlockContentCategory.CONTEXT);
        TrackEditorial saved = editorialService.upsertTrackEditorial(
            track.getId(), new TrackEditorialRequest("Metadata Test Editorial", 9105, "dek", List.of(block))
        );

        Map<String, Object> metadata = saved.getBlocks().get(0).getEmbeddingMetadata();
        assertThat(metadata)
            .containsEntry("editorialType", "TrackEditorial")
            .containsEntry("editorialId", saved.getId().toString())
            .containsEntry("trackName", "Metadata Test Track")
            .containsEntry("albumName", "Metadata Test Album")
            .containsEntry("artistName", "Metadata Test Album Artist");
    }

    @Test
    void countEditorials_reflectsTrackEditorialRowCount() {
        long before = editorialService.countEditorials();

        editorialService.upsertTrackEditorial(
            persistTrack("Count Test Track").getId(),
            new TrackEditorialRequest("Count Test Editorial", 9106, "dek", List.of())
        );

        assertThat(editorialService.countEditorials()).isEqualTo(before + 1);
    }

    @Test
    void listEditorials_matchesByEditorialTitleOrTrackName() {
        Track track = persistTrack("Searchable Track Name");
        editorialService.upsertTrackEditorial(
            track.getId(), new TrackEditorialRequest("A Wholly Different Title", 9107, "dek", List.of())
        );

        Page<TrackEditorialCatalogueDto> byTitle = editorialService.listEditorials(
            "wholly different", PageRequest.of(0, 10), UUID.randomUUID()
        );
        Page<TrackEditorialCatalogueDto> byTrackName = editorialService.listEditorials(
            "searchable track", PageRequest.of(0, 10), UUID.randomUUID()
        );

        assertThat(byTitle.getContent()).extracting(TrackEditorialCatalogueDto::trackId).contains(track.getId());
        assertThat(byTrackName.getContent()).extracting(TrackEditorialCatalogueDto::trackId).contains(track.getId());
    }

    @Test
    void listEditorials_returnsTrackAlbumFieldsAndLikeState() {
        Album album = persistAlbum("Catalogue Test Album");
        Track track = trackRepository.save(new Track(
            album, null, "Catalogue Test Track", null, null, "http://img.example/track.jpg",
            null, null, null, null, null, null
        ));
        TrackEditorial editorial = editorialService.upsertTrackEditorial(
            track.getId(), new TrackEditorialRequest("Catalogue Test Editorial", 9108, "A dek", List.of())
        );
        editorial.updateCoverImageUrl("http://img.example/editorial-cover.jpg");

        Page<TrackEditorialCatalogueDto> page = editorialService.listEditorials(
            "Catalogue Test Editorial", PageRequest.of(0, 10), UUID.randomUUID()
        );

        assertThat(page.getContent()).hasSize(1);
        TrackEditorialCatalogueDto dto = page.getContent().get(0);
        assertThat(dto.trackId()).isEqualTo(track.getId());
        assertThat(dto.trackName()).isEqualTo("Catalogue Test Track");
        assertThat(dto.editorialCoverUrl()).isEqualTo("http://img.example/editorial-cover.jpg");
        assertThat(dto.albumName()).isEqualTo("Catalogue Test Album");
        assertThat(dto.albumId()).isEqualTo(album.getId());
        assertThat(dto.artistName()).isEqualTo("Catalogue Test Album Artist");
        assertThat(dto.logNumber()).isEqualTo(9108);
        assertThat(dto.dek()).isEqualTo("A dek");
        assertThat(dto.likedByCurrentUser()).isFalse();
    }

    @Test
    void getFeaturedTracks_returnsOnlyTracksMarkedFeatured() {
        // Clears any real featured track first — this test needs a known
        // starting set, not whatever's actually curated live.
        entityManager.createQuery("UPDATE Track t SET t.featured = false").executeUpdate();

        Album album = persistAlbum("Featured Track Album");
        Track featuredTrack = trackRepository.save(new Track(
            album, null, "Featured Track", null, null, "http://img.example/featured-track.jpg",
            null, null, null, null, null, null
        ));
        Track otherTrack = trackRepository.save(new Track(
            album, null, "Not Featured Track", null, null, null, null, null, null, null, null, null
        ));
        TrackEditorial featuredEditorial = editorialService.upsertTrackEditorial(
            featuredTrack.getId(), new TrackEditorialRequest("Featured Track Editorial", 9109, "dek", List.of())
        );
        featuredEditorial.updateCoverImageUrl("http://img.example/featured-editorial-cover.jpg");
        editorialService.upsertTrackEditorial(
            otherTrack.getId(), new TrackEditorialRequest("Not Featured Track Editorial", 9110, "dek", List.of())
        );

        trackRepository.markFeatured(featuredTrack.getId());

        List<FeaturedTrackDto> featured = editorialService.getFeaturedTracks(UUID.randomUUID());

        assertThat(featured).extracting("title").containsExactly("Featured Track Editorial");
        FeaturedTrackDto dto = featured.get(0);
        assertThat(dto.logNumber()).isEqualTo(9109);
        assertThat(dto.trackName()).isEqualTo("Featured Track");
        assertThat(dto.imageUrl()).isEqualTo("http://img.example/featured-editorial-cover.jpg");
        assertThat(dto.albumName()).isEqualTo("Featured Track Album");
        assertThat(dto.artistName()).isEqualTo("Featured Track Album Artist");
    }

    @Test
    void setTrackEditorialCoverImage_uploadsUnderItsOwnKeyAndPersistsTheReturnedUrl() {
        Track track = persistTrack("Track Image Track");
        editorialService.upsertTrackEditorial(
            track.getId(), new TrackEditorialRequest("Track Image Editorial", 9111, "dek", List.of())
        );
        MockMultipartFile file = new MockMultipartFile("file", "image.jpg", "image/jpeg", "fake-bytes".getBytes());
        when(imageStorageService.upload("track-editorials/" + track.getId() + "/cover", file))
            .thenReturn("http://localhost:9000/jazzlogs-images/track-editorials/" + track.getId() + "/cover.jpg");

        editorialService.setTrackEditorialCoverImage(track.getId(), file);

        TrackEditorial reloaded = trackEditorialRepository.findByTrackId(track.getId()).orElseThrow();
        assertThat(reloaded.getCoverImageUrl()).isEqualTo("http://localhost:9000/jazzlogs-images/track-editorials/" + track.getId() + "/cover.jpg");
    }

    @Test
    void setTrackEditorialCoverImage_rejectsATrackWithNoEditorialYet() {
        Track track = persistTrack("No Editorial Track");
        MockMultipartFile file = new MockMultipartFile("file", "image.jpg", "image/jpeg", "fake-bytes".getBytes());

        ResponseStatusException ex = catchThrowableOfType(
            ResponseStatusException.class, () -> editorialService.setTrackEditorialCoverImage(track.getId(), file)
        );

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void setTrackEditorialPrincipalImage_uploadsUnderItsOwnKey() {
        Track track = persistTrack("Track Layout Images Track");
        editorialService.upsertTrackEditorial(
            track.getId(), new TrackEditorialRequest("Track Layout Images Editorial", 9112, "dek", List.of())
        );
        MockMultipartFile principal = new MockMultipartFile("file", "principal.jpg", "image/jpeg", "principal-bytes".getBytes());
        when(imageStorageService.upload("track-editorials/" + track.getId() + "/principal", principal)).thenReturn("http://img/principal.jpg");

        editorialService.setTrackEditorialPrincipalImage(track.getId(), principal);

        TrackEditorial reloaded = trackEditorialRepository.findByTrackId(track.getId()).orElseThrow();
        assertThat(reloaded.getPrincipalImageUrl()).isEqualTo("http://img/principal.jpg");
    }

    @Test
    void getRecentEditorials_clampsNToFifteen_newestFirst() {
        for (int i = 0; i < 16; i++) {
            Track track = persistTrack("Recent Editorial Track " + i);
            editorialService.upsertTrackEditorial(
                track.getId(), new TrackEditorialRequest("Recent Editorial " + i, 9500 + i, "dek", List.of())
            );
        }

        List<EditorialTrackSummaryDto> result = editorialService.getRecentEditorials(100, UUID.randomUUID());

        assertThat(result).hasSize(15);
        assertThat(result.get(0).title()).isEqualTo("Recent Editorial 15");
    }

    @Test
    void getLatestEditorial_returnsTheNewestEditorialAndItsHook() {
        Track track = persistTrack("Latest Editorial Track");
        when(embeddingService.embedBatch(List.of("A hook preview"))).thenReturn(List.of(new float[1536]));

        editorialService.upsertTrackEditorial(
            track.getId(), new TrackEditorialRequest(
                "Latest Editorial", 9113, "A dek",
                List.of(new BlockRequest(EditorialBlockType.LEAD, null, "A hook preview", BlockContentCategory.HOOK))
            )
        );

        LatestEditorialDto result = editorialService.getLatestEditorial(UUID.randomUUID());

        assertThat(result.trackId()).isEqualTo(track.getId());
        assertThat(result.hook()).isEqualTo("A hook preview");
    }

    @Test
    void getRecentEditorials_reflectsTheRequestingUsersOwnLike_notJustTheRawCount() {
        Track track = persistTrack("Liked Recent Track");
        TrackEditorial saved = editorialService.upsertTrackEditorial(
            track.getId(), new TrackEditorialRequest("Liked Recent Editorial", 9114, "dek", List.of())
        );
        UUID likingUserId = UUID.randomUUID();
        likeService.addLike(likingUserId, LikeableEntityType.EDITORIAL, saved.getId());

        List<EditorialTrackSummaryDto> likedByRequester = editorialService.getRecentEditorials(10, likingUserId);
        List<EditorialTrackSummaryDto> seenByAnotherUser = editorialService.getRecentEditorials(10, UUID.randomUUID());

        assertThat(likedByRequester.get(0).likeCount()).isEqualTo(1);
        assertThat(likedByRequester.get(0).likedByCurrentUser()).isTrue();
        assertThat(seenByAnotherUser.get(0).likeCount()).isEqualTo(1);
        assertThat(seenByAnotherUser.get(0).likedByCurrentUser()).isFalse();
    }

    @Test
    void getCatalogueCardsByTrackId_returnsEachTracksLogCard_andNothingForATrackWithoutOne() {
        Track withLog = trackRepository.save(new Track(
            persistAlbum("Carded Track Album"), null, "Carded Track", 562_000, "https://open.spotify.com/track/carded",
            null, null, null, null, null, null, null
        ));
        Track withoutLog = persistTrack("Uncarded Track");
        editorialService.upsertTrackEditorial(withLog.getId(), new TrackEditorialRequest("Carded Log", 9115, "A dek.", List.of()));
        entityManager.flush();
        entityManager.clear();

        var cards = editorialService.getCatalogueCardsByTrackId(List.of(withLog.getId(), withoutLog.getId()), UUID.randomUUID());

        assertThat(cards).containsOnlyKeys(withLog.getId());
        var card = cards.get(withLog.getId());
        assertThat(card.trackId()).isEqualTo(withLog.getId());
        assertThat(card.trackName()).isEqualTo("Carded Track");
        assertThat(card.title()).isEqualTo("Carded Log");
        assertThat(card.logNumber()).isEqualTo(9115);
        assertThat(card.albumName()).isEqualTo(withLog.getAlbum().getName());
        assertThat(card.durationMs()).isEqualTo(562_000);
        assertThat(card.spotifyUrl()).isEqualTo("https://open.spotify.com/track/carded");
        assertThat(card.likedByCurrentUser()).isFalse();
    }

    @Test
    void getCatalogueCardsByTrackId_ofNoTracks_isEmpty() {
        assertThat(editorialService.getCatalogueCardsByTrackId(List.of(), UUID.randomUUID())).isEmpty();
    }

    private Album persistAlbum(String name) {
        Artist artist = artistRepository.save(new Artist(name + " Artist", null, null, null));
        return albumRepository.save(new Album(
            List.of(artist), name, null, null, null, 2024, 1
        ));
    }

    // Log numbers far above the real catalogue's, which these tests run alongside.
    @Test
    void getEditorialsAroundLog_returnsThreeOnEachSide_inLogNumberOrder() {
        for (int number = 9000; number <= 9008; number++) {
            persistLog(number);
        }

        List<EditorialTrackSummaryDto> result = editorialService.getEditorialsAroundLog(9004, UUID.randomUUID());

        assertThat(result).extracting(EditorialTrackSummaryDto::logNumber)
            .containsExactly(9001, 9002, 9003, 9004, 9005, 9006, 9007);
    }

    @Test
    void getEditorialsAroundLog_leavesMissingNumbersOut_andSortsNumerically() {
        persistLog(9997);
        persistLog(9999);
        persistLog(10000);
        persistLog(10003);

        List<EditorialTrackSummaryDto> result = editorialService.getEditorialsAroundLog(10000, UUID.randomUUID());

        assertThat(result).extracting(EditorialTrackSummaryDto::logNumber)
            .containsExactly(9997, 9999, 10000, 10003);
    }

    @Test
    void getEditorialsAroundLog_unknownLogNumber_is404() {
        ResponseStatusException ex = catchThrowableOfType(
            ResponseStatusException.class, () -> editorialService.getEditorialsAroundLog(999_999, UUID.randomUUID())
        );

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private void persistLog(int logNumber) {
        Track track = persistTrack("Around Log Track " + logNumber);
        editorialService.upsertTrackEditorial(
            track.getId(), new TrackEditorialRequest("Around Log " + logNumber, logNumber, "dek", List.of())
        );
    }

    private Track persistTrack(String name) {
        Album album = persistAlbum(name + " Album");
        return trackRepository.save(new Track(
            album, null, name, null, null, null, null, null, null, null, null, null
        ));
    }
}
