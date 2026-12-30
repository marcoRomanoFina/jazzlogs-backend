package com.jazzlogs.backend.agent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import tools.jackson.databind.json.JsonMapper;

import com.jazzlogs.backend.agent.ToolCallRequest;
import com.jazzlogs.backend.agent.ToolExecutionResult;
import com.jazzlogs.backend.agent.tools.TasteRecommender.Reason;
import com.jazzlogs.backend.agent.tools.TasteRecommender.Recommendation;
import com.jazzlogs.backend.agent.tools.TasteRecommender.Recommendations;
import com.jazzlogs.backend.agent.tools.TasteRecommender.Seed;
import com.jazzlogs.backend.graph.VocabularyDimension;

// The ranking is TasteRecommenderTest's job — here it is a mock, and these
// cover the tool's own part: whose taste, the request as filters, and what
// the model is told when there is nothing to give.
@ExtendWith(MockitoExtension.class)
class GraphRecommendToolTest {

    private static final UUID USER_ID = UUID.randomUUID();

    @Mock
    private TasteRecommender tasteRecommender;

    private GraphRecommendTool tool;

    @BeforeEach
    void setUp() {
        tool = new GraphRecommendTool(tasteRecommender, new JsonMapper());
    }

    @Test
    @SuppressWarnings("unchecked")
    void requestTags_narrowTheChattingUsersPicks() {
        when(tasteRecommender.recommend(eq(USER_ID), any())).thenReturn(new Recommendations(true, List.of(), List.of()));

        tool.execute(call("{\"contexts\":[\"MORNING_COFFEE\"]}"), USER_ID);

        ArgumentCaptor<Map<VocabularyDimension, List<String>>> required = ArgumentCaptor.forClass(Map.class);
        verify(tasteRecommender).recommend(eq(USER_ID), required.capture());
        assertThat(required.getValue().get(VocabularyDimension.CONTEXT)).containsExactly("MORNING_COFFEE");
        assertThat(required.getValue().get(VocabularyDimension.MOOD)).isEmpty();
    }

    // The weight is already in the score: it stays out of what the model reads.
    @Test
    void picks_reachTheModelWithoutWeights() {
        UUID trackId = UUID.randomUUID();
        when(tasteRecommender.recommend(eq(USER_ID), any())).thenReturn(new Recommendations(true,
            List.of(new Seed("Maiden Voyage", "they rated it 5")),
            List.of(new Recommendation(trackId, "Empty Pockets", 3.0,
                List.of(new Reason("SHARED_MUSICIAN", "Herbie Hancock", "Maiden Voyage", UUID.randomUUID(), 3.0))))));

        ToolExecutionResult result = tool.execute(call("{}"), USER_ID);

        assertThat(result.payload())
            .contains("\"seeds\":[{\"name\":\"Maiden Voyage\",\"why\":\"they rated it 5\"}]", "\"via\":\"Maiden Voyage\"")
            .doesNotContain("weight", "viaTrackId");
    }

    @Test
    void noTasteYet_pointsToFindTracks() {
        when(tasteRecommender.recommend(eq(USER_ID), any())).thenReturn(new Recommendations(false, List.of(), List.of()));

        ToolExecutionResult result = tool.execute(call("{}"), USER_ID);

        assertThat(result.success()).isTrue();
        assertThat(result.payload()).contains("Nothing of theirs to start from", FindTracksTool.NAME);
    }

    @Test
    void unknownCode_neverReachesTheRecommender() {
        assertThatThrownBy(() -> tool.execute(call("{\"moods\":[\"SORT_OF_SAD\"]}"), USER_ID))
            .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(tasteRecommender);
    }

    private static ToolCallRequest call(String argumentsJson) {
        return new ToolCallRequest("call_1", GraphRecommendTool.NAME, argumentsJson);
    }
}
