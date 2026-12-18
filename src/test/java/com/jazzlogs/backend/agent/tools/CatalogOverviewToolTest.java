package com.jazzlogs.backend.agent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;

import tools.jackson.databind.json.JsonMapper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.jazzlogs.backend.agent.ToolCallRequest;
import com.jazzlogs.backend.agent.ToolExecutionResult;
import com.jazzlogs.backend.editorial.EditorialTrackSummaryRow;
import com.jazzlogs.backend.editorial.TrackEditorialRepository;
import com.jazzlogs.backend.graph.ArtistCredits;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.TagCount;
import com.jazzlogs.backend.graph.VocabularyDimension;

// The Cypher counts are GraphService's; here they are mocks, and these cover
// the tool's own part: counting only logged tracks, the empty catalog, the
// artist cut, and the shape of what it hands back.
@ExtendWith(MockitoExtension.class)
class CatalogOverviewToolTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    // CatalogOverviewTool never reads userId — any fixed value works here.
    private static final UUID USER_ID = UUID.randomUUID();

    @Mock
    private TrackEditorialRepository trackEditorialRepository;

    @Mock
    private GraphService graphService;

    private CatalogOverviewTool tool;

    @BeforeEach
    void setUp() {
        tool = new CatalogOverviewTool(trackEditorialRepository, graphService, new JsonMapper());
    }

    @Test
    void countsTheLoggedCatalog() throws Exception {
        List<UUID> trackIds = List.of(UUID.randomUUID(), UUID.randomUUID());
        when(trackEditorialRepository.findAllTrackIds()).thenReturn(trackIds);
        when(trackEditorialRepository.findHighestLogNumbers(PageRequest.of(0, 1))).thenReturn(List.of(row(16)));
        when(graphService.countTagsAmong(trackIds)).thenReturn(Map.of(
            VocabularyDimension.STYLE, List.of(new TagCount("HARD_BOP", 2))
        ));
        when(graphService.countArtistCreditsAmong(trackIds)).thenReturn(List.of(
            new ArtistCredits(UUID.randomUUID(), "Herbie Hancock", 1, 1)
        ));

        JsonNode json = run();

        assertThat(json.get("content").asText()).contains("2 log(s)", "#16", "1 artist(s)");
        JsonNode metadata = json.get("metadata");
        assertThat(metadata.get("totalLogs").asInt()).isEqualTo(2);
        assertThat(metadata.get("latestLogNumber").asInt()).isEqualTo(16);
        assertThat(metadata.get("tags").get("STYLE").get(0).get("code").asText()).isEqualTo("HARD_BOP");
        assertThat(metadata.get("tags").get("STYLE").get(0).get("tracks").asInt()).isEqualTo(2);
        JsonNode artist = metadata.get("artists").get(0);
        assertThat(artist.get("artistName").asText()).isEqualTo("Herbie Hancock");
        assertThat(artist.get("asLeader").asInt()).isEqualTo(1);
        assertThat(artist.get("asSideman").asInt()).isEqualTo(1);
    }

    @Test
    void manyArtists_keepsTheMostCredited_andCountsThemAll() throws Exception {
        List<UUID> trackIds = List.of(UUID.randomUUID());
        when(trackEditorialRepository.findAllTrackIds()).thenReturn(trackIds);
        when(trackEditorialRepository.findHighestLogNumbers(PageRequest.of(0, 1))).thenReturn(List.of(row(1)));
        when(graphService.countTagsAmong(trackIds)).thenReturn(Map.of());
        List<ArtistCredits> many = IntStream.range(0, CatalogOverviewTool.MAX_ARTISTS + 5)
            .mapToObj(i -> new ArtistCredits(UUID.randomUUID(), "Artist " + i, 0, 1))
            .toList();
        when(graphService.countArtistCreditsAmong(trackIds)).thenReturn(many);

        JsonNode metadata = run().get("metadata");

        assertThat(metadata.get("artists")).hasSize(CatalogOverviewTool.MAX_ARTISTS);
        assertThat(metadata.get("totalArtists").asInt()).isEqualTo(CatalogOverviewTool.MAX_ARTISTS + 5);
    }

    @Test
    void noLogsYet_saysSoWithoutTouchingTheGraph() throws Exception {
        when(trackEditorialRepository.findAllTrackIds()).thenReturn(List.of());

        JsonNode json = run();

        assertThat(json.get("content").asText()).contains("no logs yet");
        assertThat(json.get("metadata").get("totalLogs").asInt()).isZero();
        verifyNoInteractions(graphService);
    }

    private JsonNode run() throws Exception {
        ToolExecutionResult result = tool.execute(new ToolCallRequest("call_1", CatalogOverviewTool.NAME, "{}"), USER_ID);
        assertThat(result.success()).isTrue();
        return JSON.readTree(result.payload());
    }

    private static EditorialTrackSummaryRow row(int logNumber) {
        return new EditorialTrackSummaryRow(
            UUID.randomUUID(), "A title", logNumber, "A dek.", UUID.randomUUID(), "A track", null,
            "An album", "An artist", Instant.parse("2026-09-01T10:00:00Z"), 0
        );
    }
}
