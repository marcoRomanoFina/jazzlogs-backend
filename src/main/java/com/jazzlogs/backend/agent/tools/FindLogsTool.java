package com.jazzlogs.backend.agent.tools;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import com.jazzlogs.backend.agent.ToolCallRequest;
import com.jazzlogs.backend.agent.ToolExecutionResult;
import com.jazzlogs.backend.editorial.EditorialTrackSummaryRow;
import com.jazzlogs.backend.editorial.TrackEditorialRepository;

/**
 * Finds logs by where they sit in the series rather than by what they are
 * about: one log by its number, or the newest ones. It only points at the
 * logs — the agent reads one with {@link EditorialContentTool}, like any
 * other track. "Newest" means the highest log numbers, not the most recently
 * created rows: the series is numbered in the order it is meant to be read.
 */
@Component
public class FindLogsTool extends JazzTool {

    public static final String NAME = "FIND_LOGS";

    static final int MAX_LATEST = 5;

    private static final Map<String, Object> SCHEMA = Map.of(
        "type", "object",
        "properties", Map.of(
            "logNumber", Map.of(
                "type", "integer",
                "description", "One log, by its number (\"log #12\")."
            ),
            "latest", Map.of(
                "type", "integer",
                "description", "The newest logs — the highest numbers — this many of them (1 to " + MAX_LATEST + "), highest first."
            )
        ),
        "required", List.of()
    );

    private final JsonMapper objectMapper;
    private final TrackEditorialRepository trackEditorialRepository;

    public FindLogsTool(TrackEditorialRepository trackEditorialRepository, JsonMapper objectMapper) {
        super(
            NAME,
            "Find logs by number or by how recent they are, when the user names a log that way "
                + "(\"log #12\", \"the last log\", \"the latest three\"). Give logNumber for one log, or "
                + "latest for the newest ones — one of the two, not both; with neither you get the newest "
                + "log. Returns each log's number and its track (entityId, entityName) — nothing else: "
                + "read the track with EDITORIAL_CONTENT for the log itself.",
            "Finding the log"
        );
        this.trackEditorialRepository = trackEditorialRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    protected Map<String, Object> schema() {
        return SCHEMA;
    }

    /** Looks up one log by number, or the newest ones. */
    @Override
    public ToolExecutionResult execute(ToolCallRequest call, UUID userId) {
        Args args = parseArgs(call.argumentsJson());
        if (args.logNumber() != null && args.latest() != null) {
            throw new IllegalArgumentException("Give logNumber or latest, not both.");
        }

        List<EditorialTrackSummaryRow> rows;
        String content;
        if (args.logNumber() != null) {
            int number = args.logNumber();
            rows = trackEditorialRepository.findByLogNumberBetween(number, number);
            content = rows.isEmpty()
                ? "There is no log #" + number + "."
                : "Log #" + number + " found.";
        } else {
            int count = args.latest() == null ? 1 : args.latest();
            if (count < 1 || count > MAX_LATEST) {
                throw new IllegalArgumentException("latest must be between 1 and " + MAX_LATEST + ", got " + count);
            }
            rows = trackEditorialRepository.findHighestLogNumbers(PageRequest.of(0, count));
            content = rows.isEmpty() ? "There are no logs yet." : "The " + rows.size() + " newest log(s), newest first.";
        }

        List<FoundLog> logs = rows.stream().map(FindLogsTool::toFoundLog).toList();
        return new ToolExecutionResult(writeJson(new Output(content, new Metadata(logs))), true);
    }

    private static FoundLog toFoundLog(EditorialTrackSummaryRow row) {
        return new FoundLog(
            row.logNumber(),
            row.trackId(),
            row.trackName()
        );
    }

    /** Parses the model's raw JSON args, rejecting malformed JSON. */
    private Args parseArgs(String argumentsJson) {
        try {
            return objectMapper.readValue(argumentsJson, Args.class);
        } catch (JacksonException e) {
            throw new IllegalArgumentException(NAME + " arguments were not valid JSON: " + e.getMessage(), e);
        }
    }

    /** Serializes the tool's output — a failure here is our bug, not the model's, hence {@link IllegalStateException}. */
    private String writeJson(Output output) {
        try {
            return objectMapper.writeValueAsString(output);
        } catch (JacksonException e) {
            throw new IllegalStateException("Failed to serialize " + NAME + " output", e);
        }
    }

    /** The model's raw tool-call arguments, before validation. */
    private record Args(Integer logNumber, Integer latest) {
    }

    /** One log as the model sees it: just what it needs to read its track next — EDITORIAL_CONTENT has the rest. */
    record FoundLog(int logNumber, UUID entityId, String entityName) {
    }

    /** The tool's structured payload, alongside the summary line. */
    private record Metadata(List<FoundLog> logs) {
    }

    /** The tool's full JSON result shape — conversational summary plus structured metadata. */
    private record Output(String content, Metadata metadata) {
    }
}
