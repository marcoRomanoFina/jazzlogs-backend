package com.jazzlogs.backend.agent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import tools.jackson.databind.json.JsonMapper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.jazzlogs.backend.agent.ToolCallRequest;
import com.jazzlogs.backend.agent.ToolExecutionResult;
import com.jazzlogs.backend.agent.tools.UserTasteReader.TrackActivity;
import com.jazzlogs.backend.agent.tools.UserTasteReader.UserTaste;
import com.jazzlogs.backend.graph.LearnedTaste;
import com.jazzlogs.backend.graph.TagCount;
import com.jazzlogs.backend.graph.TastePolarity;
import com.jazzlogs.backend.graph.TasteTargetType;
import com.jazzlogs.backend.graph.VocabularyDimension;

// What is read is UserTasteReaderTest's job — here it is a mock, and these
// cover the tool's own part: whose history it reads, and the shape it hands back.
@ExtendWith(MockitoExtension.class)
class UserTasteToolTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Mock
    private UserTasteReader userTasteReader;

    private UserTasteTool tool;

    @BeforeEach
    void setUp() {
        tool = new UserTasteTool(userTasteReader, new JsonMapper());
    }

    @Test
    void readsTheChattingUsersHistory_whateverTheArguments() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID trackId = UUID.randomUUID();
        when(userTasteReader.read(userId)).thenReturn(new UserTaste(
            List.of(new LearnedTaste(TastePolarity.LIKES, TasteTargetType.INSTRUMENT, "DOUBLE_BASS", "Double Bass", LocalDate.of(2026, 12, 19))),
            1,
            List.of(new TrackActivity(trackId, "Ceora", "Lee Morgan", "Cornbread", true, true, 4.5, false)),
            "FAVOURITES",
            Map.of(VocabularyDimension.MOOD, List.of(new TagCount("WARM", 1))),
            List.of()
        ));

        JsonNode json = run("{\"userId\":\"" + UUID.randomUUID() + "\"}", userId);

        assertThat(json.get("content").asText()).contains("told you 1 thing(s)", "1 track(s)", "FAVOURITES");
        JsonNode learned = json.get("metadata").get("learned").get(0);
        assertThat(learned.get("polarity").asText()).isEqualTo("LIKES");
        assertThat(learned.get("target").asText()).isEqualTo("DOUBLE_BASS");
        assertThat(learned.get("saidOn").asText()).isEqualTo("2026-12-19");
        JsonNode track = json.get("metadata").get("tracks").get(0);
        assertThat(track.get("entityId").asText()).isEqualTo(trackId.toString());
        assertThat(track.get("likedLog").asBoolean()).isTrue();
        assertThat(track.get("rating").asDouble()).isEqualTo(4.5);
        assertThat(json.get("metadata").get("topTags").get("MOOD").get(0).get("code").asText()).isEqualTo("WARM");
    }

    @Test
    void noActivity_saysSo() throws Exception {
        UUID userId = UUID.randomUUID();
        when(userTasteReader.read(userId)).thenReturn(new UserTaste(List.of(), 0, List.of(), null, Map.of(), List.of()));

        JsonNode json = run("{}", userId);

        assertThat(json.get("content").asText()).contains("haven't told you anything", "No activity");
    }

    private JsonNode run(String argumentsJson, UUID userId) throws Exception {
        ToolExecutionResult result = tool.execute(new ToolCallRequest("call_1", UserTasteTool.NAME, argumentsJson), userId);
        assertThat(result.success()).isTrue();
        return JSON.readTree(result.payload());
    }
}
