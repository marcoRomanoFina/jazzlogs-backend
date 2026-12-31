package com.jazzlogs.backend.agent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import tools.jackson.databind.json.JsonMapper;

import com.jazzlogs.backend.agent.ToolCallRequest;
import com.jazzlogs.backend.agent.ToolExecutionResult;
import com.jazzlogs.backend.artist.ArtistRepository;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.TastePolarity;
import com.jazzlogs.backend.graph.TasteTargetType;
import com.jazzlogs.backend.track.TrackRepository;

// The Cypher write is GraphService's; here it is a mock, and these cover the
// tool's own part: that only exact, existing targets reach the graph, and that
// it is always the chatting user's taste being recorded.
@ExtendWith(MockitoExtension.class)
class RecordTasteToolTest {

    private static final UUID USER_ID = UUID.randomUUID();

    @Mock
    private GraphService graphService;

    @Mock
    private TrackRepository trackRepository;

    @Mock
    private ArtistRepository artistRepository;

    private RecordTasteTool tool;

    @BeforeEach
    void setUp() {
        tool = new RecordTasteTool(graphService, trackRepository, artistRepository, new JsonMapper());
    }

    @Test
    void vocabularyTag_isRecordedForTheChattingUser() {
        when(graphService.recordTaste(USER_ID, TastePolarity.DISLIKES, TasteTargetType.STYLE, "FREE_JAZZ")).thenReturn(true);

        ToolExecutionResult result = tool.execute(call("DISLIKES", "STYLE", "FREE_JAZZ"), USER_ID);

        assertThat(result.success()).isTrue();
        assertThat(result.payload()).contains("dislikes STYLE FREE_JAZZ");
    }

    @Test
    void catalogTrack_isCheckedThenRecorded() {
        UUID trackId = UUID.randomUUID();
        when(trackRepository.existsById(trackId)).thenReturn(true);
        when(graphService.recordTaste(USER_ID, TastePolarity.LIKES, TasteTargetType.TRACK, trackId.toString())).thenReturn(true);

        tool.execute(call("LIKES", "TRACK", trackId.toString()), USER_ID);

        verify(graphService).recordTaste(USER_ID, TastePolarity.LIKES, TasteTargetType.TRACK, trackId.toString());
    }

    @Test
    void codeOutsideTheVocabulary_neverReachesTheGraph() {
        assertThatThrownBy(() -> tool.execute(call("LIKES", "MOOD", "SORT_OF_SAD"), USER_ID))
            .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(graphService);
    }

    @Test
    void artistNotInTheCatalog_tellsTheModelToResolveIt() {
        UUID artistId = UUID.randomUUID();
        when(artistRepository.existsById(artistId)).thenReturn(false);

        assertThatThrownBy(() -> tool.execute(call("LIKES", "ARTIST", artistId.toString()), USER_ID))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(ResolveJazzlogsEntityTool.NAME);
        verifyNoInteractions(graphService);
    }

    @Test
    void unknownPolarity_throws() {
        assertThatThrownBy(() -> tool.execute(call("LOVES", "STYLE", "FREE_JAZZ"), USER_ID))
            .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(graphService);
    }

    @Test
    void targetMissingFromTheGraph_isReportedAsNotRecorded() {
        when(graphService.recordTaste(any(), any(), any(), any())).thenReturn(false);

        assertThatThrownBy(() -> tool.execute(call("LIKES", "INSTRUMENT", "DOUBLE_BASS"), USER_ID))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("nothing was recorded");
    }

    private static ToolCallRequest call(String polarity, String targetType, String target) {
        return new ToolCallRequest("call_1", RecordTasteTool.NAME,
            "{\"polarity\":\"" + polarity + "\",\"targetType\":\"" + targetType + "\",\"target\":\"" + target + "\"}");
    }
}
