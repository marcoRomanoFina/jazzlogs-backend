package com.jazzlogs.backend.agent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.TasteTargetType;

// The Cypher delete is GraphService's; here it is a mock, and these cover the
// tool's own part: whose taste is forgotten, and that only well-formed targets
// reach the graph.
@ExtendWith(MockitoExtension.class)
class ForgetTasteToolTest {

    private static final UUID USER_ID = UUID.randomUUID();

    @Mock
    private GraphService graphService;

    private ForgetTasteTool tool;

    @BeforeEach
    void setUp() {
        tool = new ForgetTasteTool(graphService, new JsonMapper());
    }

    @Test
    void knownTaste_isForgottenForTheChattingUser() {
        when(graphService.forgetTaste(USER_ID, TasteTargetType.STYLE, "FREE_JAZZ")).thenReturn(true);

        ToolExecutionResult result = tool.execute(call("STYLE", "FREE_JAZZ"), USER_ID);

        assertThat(result.success()).isTrue();
        assertThat(result.payload()).contains("Forgotten");
    }

    @Test
    void nothingKnown_isNotAnError() {
        UUID artistId = UUID.randomUUID();
        when(graphService.forgetTaste(USER_ID, TasteTargetType.ARTIST, artistId.toString())).thenReturn(false);

        ToolExecutionResult result = tool.execute(call("ARTIST", artistId.toString()), USER_ID);

        assertThat(result.success()).isTrue();
        assertThat(result.payload()).contains("nothing to forget");
        verify(graphService).forgetTaste(USER_ID, TasteTargetType.ARTIST, artistId.toString());
    }

    @Test
    void malformedTarget_neverReachesTheGraph() {
        assertThatThrownBy(() -> tool.execute(call("TRACK", "Ceora"), USER_ID))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not a valid track id");
        verifyNoInteractions(graphService);
    }

    private static ToolCallRequest call(String targetType, String target) {
        return new ToolCallRequest("call_1", ForgetTasteTool.NAME,
            "{\"targetType\":\"" + targetType + "\",\"target\":\"" + target + "\"}");
    }
}
