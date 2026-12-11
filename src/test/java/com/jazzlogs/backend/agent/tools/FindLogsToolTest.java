package com.jazzlogs.backend.agent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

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

@ExtendWith(MockitoExtension.class)
class FindLogsToolTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    // FindLogsTool never reads userId — any fixed value works here.
    private static final UUID USER_ID = UUID.randomUUID();

    @Mock
    private TrackEditorialRepository trackEditorialRepository;

    private FindLogsTool tool;

    @BeforeEach
    void setUp() {
        tool = new FindLogsTool(trackEditorialRepository, new JsonMapper());
    }

    @Test
    void logNumber_returnsThatLogAndItsTrack() throws Exception {
        EditorialTrackSummaryRow row = row(12, "So What");
        when(trackEditorialRepository.findByLogNumberBetween(12, 12)).thenReturn(List.of(row));

        JsonNode json = run("{\"logNumber\":12}");

        assertThat(json.get("content").asText()).contains("Log #12");
        JsonNode log = json.get("metadata").get("logs").get(0);
        assertThat(log.get("logNumber").asInt()).isEqualTo(12);
        assertThat(log.get("entityId").asText()).isEqualTo(row.trackId().toString());
        assertThat(log.get("entityName").asText()).isEqualTo("So What");
        assertThat(log.size()).isEqualTo(3);
    }

    @Test
    void unknownLogNumber_saysSoInsteadOfFailing() throws Exception {
        when(trackEditorialRepository.findByLogNumberBetween(99, 99)).thenReturn(List.of());

        JsonNode json = run("{\"logNumber\":99}");

        assertThat(json.get("content").asText()).contains("no log #99");
        assertThat(json.get("metadata").get("logs")).isEmpty();
    }

    @Test
    void noArguments_returnsTheNewestLog() throws Exception {
        when(trackEditorialRepository.findHighestLogNumbers(PageRequest.of(0, 1))).thenReturn(List.of(row(20, "Blue in Green")));

        JsonNode json = run("{}");

        assertThat(json.get("metadata").get("logs")).hasSize(1);
        assertThat(json.get("metadata").get("logs").get(0).get("logNumber").asInt()).isEqualTo(20);
    }

    @Test
    void latest_returnsThatManyNewestFirst() throws Exception {
        when(trackEditorialRepository.findHighestLogNumbers(PageRequest.of(0, 2)))
            .thenReturn(List.of(row(20, "Blue in Green"), row(19, "So What")));

        JsonNode json = run("{\"latest\":2}");

        JsonNode logs = json.get("metadata").get("logs");
        assertThat(logs).hasSize(2);
        assertThat(logs.get(0).get("logNumber").asInt()).isEqualTo(20);
    }

    @Test
    void latestOutOfRange_throws() {
        assertThatThrownBy(() -> tool.execute(callWith("{\"latest\":" + (FindLogsTool.MAX_LATEST + 1) + "}"), USER_ID))
            .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(trackEditorialRepository);
    }

    @Test
    void bothArguments_throws() {
        assertThatThrownBy(() -> tool.execute(callWith("{\"logNumber\":3,\"latest\":2}"), USER_ID))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not both");
        verifyNoInteractions(trackEditorialRepository);
    }

    private JsonNode run(String argumentsJson) throws Exception {
        ToolExecutionResult result = tool.execute(callWith(argumentsJson), USER_ID);
        assertThat(result.success()).isTrue();
        return JSON.readTree(result.payload());
    }

    private static ToolCallRequest callWith(String argumentsJson) {
        return new ToolCallRequest("call_1", FindLogsTool.NAME, argumentsJson);
    }

    private static EditorialTrackSummaryRow row(int logNumber, String trackName) {
        return new EditorialTrackSummaryRow(
            UUID.randomUUID(), "A title", logNumber, "A dek.", UUID.randomUUID(), trackName, null,
            "Kind of Blue", "Miles Davis", Instant.parse("2026-09-01T10:00:00Z"), 0
        );
    }
}
